package folio.answer

import folio.compute.Exact
import folio.compute.Formula
import folio.compute.Refused
import folio.compute.Roots
import folio.compute.Term
import java.math.BigDecimal
import java.util.Locale
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * A figure that can be tried out. Whoever wrote it gave only what goes in; every number drawn is worked out here, the same way on every device and
 * without any model. What cannot be worked out is said in words and nothing is drawn for it.
 */
sealed class Live {
    /** One value a person can change, exactly or with a slider. [group] keeps a count beside its total. */
    data class Control(val name: String, val label: String, val value: Exact, val low: Exact, val high: Exact, val step: Exact, val whole: Boolean = false)
    /** A line with gaps where it has no value, or the height of one bar for each name along the axis. */
    data class Track(val name: String, val points: List<Pair<Double, Double?>>)
    data class Mark(val x: Double, val y: Double, val words: String)
    data class Axis(val low: Double, val high: Double, val ticks: List<Double>, val words: String = "") {
        /** As many places as tell two ticks apart: 2020.5 is not 2021. */
        private val places = ticks.zipWithNext { a, b -> b - a }.minOrNull()?.let { maxOf(0, Math.ceil(-Math.log10(it) - 1e-9).toInt()) } ?: 0
        fun label(v: Double): String = BigDecimal(v).setScale(places.coerceAtMost(12), java.math.RoundingMode.HALF_EVEN).let { if (it.signum() == 0) "0" else it.stripTrailingZeros().toPlainString() }.replace('-', '−')
    }
    /** [names] is empty for a curve and holds the words under the bars otherwise. [says] is worked out, [warns] says what it does not show. */
    class Drawn(val tracks: List<Track>, val marks: List<Mark>, val names: List<String>, val across: Axis, val up: Axis, val table: List<List<String>>, val says: List<String>, val warns: List<String>, val percent: Boolean = false) {
        val spoken get() = (says + warns).joinToString(" ")
    }

    abstract val kind: String
    abstract val title: String
    /** The formula or relation the figure is of, as TeX. */
    abstract val tex: String
    /** What a button that draws it says. */
    abstract val offer: String
    /** What an answer made of it alone is called. */
    abstract val name: String
    abstract val controls: List<Control>
    /** What goes in, in one line for a reader without the figure. */
    abstract fun given(): String
    /** With one value changed. Throws [Refused] with the reason when the figure has no meaning with it. */
    abstract fun with(name: String, value: Exact): Live
    /** Nearer or farther along the axis. Only a curve has that. */
    open fun zoomed(nearer: Boolean): Live = this
    protected abstract fun lines(): List<String>
    abstract val drawn: Drawn
    fun source() = "```$kind\n" + lines().joinToString("\n") + "\n```"
    fun block() = Block(Part.LIVE, lines().joinToString("\n"), items = listOf(Item(kind)))
    /** What is said now and was not said before the change, by its place. */
    fun changed(before: Live): Set<Int> = before.drawn.let { b -> (drawn.says + drawn.warns).mapIndexedNotNull { i, s -> i.takeIf { s !in b.says && s !in b.warns } }.toSet() }

    companion object {
        val KINDS = setOf("graph", "rates", "attention")
        fun read(kind: String, lines: List<String>): Live = lines.map { it.trim().replace('−', '-') }.filter { it.isNotEmpty() }.let { l -> when (kind) {
            "graph" -> Graph.read(l); "rates" -> Rates.read(l); "attention" -> Attention.read(l); else -> throw Refused("Folio does not know this kind of figure.") } }
        private val scaled = Regex("""softmax.{0,60}?(?:√|sqrt|\\sqrt).{0,6}?d""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)); private val counts = Regex("""^[^:\n]{1,40}:.*\d\s*(?:/|of|out of)\s*\d.*,.*\d\s*(?:/|of|out of)\s*\d.*$""")
        /** What can be drawn from words that are there: a formula of a curve, counts by kind, or the attention formula with scores to try. Nothing is guessed beyond them. */
        fun found(text: String): List<Live> { val lines = text.take(20_000).lines().map { it.trim().removePrefix("-").removePrefix("•").trim() }; val out = ArrayList<Live>()
            for (l in lines) if (l.length < 80) Graph.from(l.trimEnd('.', ','))?.let { out += it }
            var i = 0; while (i < lines.size) { var j = i; while (j < lines.size && lines[j].length < 400 && counts.matches(lines[j])) j++; if (j - i in 2..5) runCatching { Rates.read(lines.subList(i, j)) }.getOrNull()?.let { out += it }; i = maxOf(j, i) + 1 }
            if (scaled.containsMatchIn(text)) out += Attention.read(listOf("size: 4", "scores: 0, 2", "words: first word, second word")); return out.distinctBy { it.source() }.take(3) }
        /** An answer made of one figure, on this device. */
        fun answer(l: Live, id: String, question: String, doc: String, route: String, at: Long) = Answer(id, question, doc = doc, route = route, made = at).adding(l.block(), at)
        fun of(b: Block): Live? = if (b.part != Part.LIVE) null else runCatching { read(b.items.first().text, b.text.lines()) }.getOrNull()
        /** The exact value of what a person typed, or the reason it is none. */
        fun number(t: String): Exact { val s = t.trim().replace('−', '-'); Regex("""(-?\d{1,40}) ?/ ?(\d{1,40})""").matchEntire(s)?.let { m -> val u = m.groupValues[2].toBigInteger(); if (u.signum() == 0) throw Refused("Nothing can be divided by 0."); return Exact.of(m.groupValues[1].toBigInteger(), u) }
            if (!Regex("""-?(?:\d{1,12}(?:\.\d{1,40})?|\.\d{1,40})""").matches(s)) throw Refused("“${t.trim().take(24)}” is not a number Folio can use here. Write it like 12 or 0.5."); return Exact.of(BigDecimal(s)) }
        /** As it is when it can be written out, else rounded and marked. */
        fun say(v: Exact, places: Int = 3): String { v.whole()?.stripTrailingZeros()?.let { if (it.scale() <= places + 3) return it.toPlainString().replace('-', '−'); return "≈ " + it.setScale(places, java.math.RoundingMode.HALF_EVEN).toPlainString().replace('-', '−') }; val (t, exact) = v.written(places); return (if (exact) "" else "≈ ") + t.replace('-', '−') }
        fun share(v: Exact): String = say(v * Exact.of(100), 1) + "%"
        internal fun fraction(v: Double, digits: Int) = "%,.${digits}f".format(Locale.ROOT, v).replace('-', '−')
        /** Round steps that cover the range, five to nine of them. */
        fun axis(low: Double, high: Double, words: String = ""): Axis {
            val (a, b) = if (high - low < 1e-12) (low - 1) to (high + 1) else low to high; val raw = (b - a) / 6; val ten = Math.pow(10.0, Math.floor(Math.log10(raw))); val step = ten * when { raw / ten < 1.5 -> 1.0; raw / ten < 3.5 -> 2.0; raw / ten < 7.5 -> 5.0; else -> 10.0 }
            val first = Math.ceil(a / step - 1e-9); val ticks = generateSequence(first) { it + 1 }.map { it * step }.takeWhile { it <= b + step * 1e-9 }.take(24).map { if (Math.abs(it) < step * 1e-9) 0.0 else it }.toList(); return Axis(a, b, ticks, words) }
        fun tick(v: Double): String = BigDecimal(v).round(java.math.MathContext(4)).stripTrailingZeros().let { if (it.abs() >= BigDecimal("1e7") || it.signum() != 0 && it.abs() < BigDecimal("1e-4")) it.toString() else it.toPlainString() }.replace('-', '−')
        /** x = 3, and x ≈ 3.142 when it was rounded. */
        internal fun equal(name: String, v: String) = if (v.startsWith("≈")) "$name $v" else "$name = $v"
        internal val Z = Exact.of(0L); internal val ONE = Exact.of(1L)
        internal val Exact.double get() = decimal(java.math.MathContext.DECIMAL64).toDouble()
        internal fun words(line: String) = line.substringBefore(':').trim().lowercase() to line.substringAfter(':', "").trim()
    }
}

/** y = a x² + b x + c and everything simpler, with the values of its letters. */
class Graph private constructor(private val formula: String, private val term: Term, private val x: String, private val y: String, val values: Map<String, Exact>, val from: Exact, val to: Exact, override val title: String) : Live() {
    override val kind get() = "graph"
    /** What stands before 1, x and x², lowest first. */
    val parts: List<Exact> = poly(term).let { p -> p + List(3 - p.size) { Z } }
    private fun poly(t: Term): List<Exact> = when (t) {
        is Term.Value -> if (t.amount.dims.isNotEmpty()) throw Refused("A graph takes plain numbers, without units.") else listOf(t.amount.value)
        is Term.Name -> if (t.name == x) listOf(Z, ONE) else listOf(values[t.name] ?: throw Refused("Give ${t.name} a value, like ${t.name} = 1."))
        is Term.Minus -> poly(t.of).map { -it }
        is Term.Power -> if (t.n < 0) throw Refused(TOO_FAR) else (1..t.n).fold(listOf(ONE)) { p, _ -> times(p, poly(t.of)) }
        is Term.Two -> { val a = poly(t.a); val b = poly(t.b); fun List<Exact>.at(i: Int) = getOrElse(i) { Z }
            when (t.sign) { '+' -> trim(List(maxOf(a.size, b.size)) { a.at(it) + b.at(it) }); '−', '-' -> trim(List(maxOf(a.size, b.size)) { a.at(it) - b.at(it) }); '×', '*' -> times(a, b)
                else -> { if (trim(b).size > 1) throw Refused(TOO_FAR); if (b[0] == Z) throw Refused("Nothing can be divided by 0."); a.map { it / b[0] } } } }
    }
    private fun trim(p: List<Exact>) = p.dropLastWhile { it == Z }.ifEmpty { listOf(Z) }
    private fun times(a: List<Exact>, b: List<Exact>): List<Exact> { val out = MutableList(a.size + b.size - 1) { Z }; a.forEachIndexed { i, p -> b.forEachIndexed { j, q -> out[i + j] = out[i + j] + p * q } }; return trim(out).also { if (it.size > 3) throw Refused(TOO_FAR) } }
    fun at(v: Exact): Exact = parts[0] + (parts[1] + parts[2] * v) * v

    override val tex get() = "$y = " + shown.substringAfter('=').trim().replace("×", " \\cdot ").replace(Regex("\\s+"), " ").replace("²", "^2")
    override val controls: List<Control> get() = values.map { (n, v) -> val most = maxOf(Exact.of(10L), (if (v < Z) -v else v) * Exact.of(2L)); Control(n, n, v, -most, most, if (most <= Exact.of(20L)) Exact.of("0.1") else most / Exact.of(100L)) } +
        listOf(Control("from", "$x from", from, -FAR, FAR, ONE), Control("to", "$x to", to, -FAR, FAR, ONE))
    private fun copy(values: Map<String, Exact> = this.values, from: Exact = this.from, to: Exact = this.to): Graph {
        if (from < -FAR || to > FAR) throw Refused("The axis goes from −1,000,000 to 1,000,000 at most."); if (to - from < Exact.of("0.001")) throw Refused("The axis has to end at a higher number than it starts.")
        if (values.values.any { it < -FAR || it > FAR }) throw Refused("Folio draws with values up to 1,000,000."); return Graph(formula, term, x, y, values, from, to, title) }
    override fun with(name: String, value: Exact): Live = when (name) { "from" -> copy(from = value); "to" -> copy(to = value); in values -> copy(values = values + (name to value)); else -> throw Refused("$name is not in this formula.") }
    /** The way a person writes it: ax² and not a × x². */
    private val shown = formula.replace(Regex("""(?<=[\p{L}\d)²]) × (?=[\p{L}(])"""), "")
    override val offer get() = "Draw $shown"
    override val name get() = shown
    override fun given() = shown + if (values.isEmpty()) "" else " with " + values.map { (n, v) -> equal(n, say(v)) }.joinToString(", ")
    override fun zoomed(nearer: Boolean): Live { val mid = (from + to) / Exact.of(2L); val half = (to - from) / Exact.of(2L) * if (nearer) Exact.of("0.5") else Exact.of(2L); return runCatching { copy(from = mid - half, to = mid + half) }.getOrDefault(this) }
    override fun lines() = listOfNotNull(title.takeIf { it.isNotBlank() }?.let { "title: $it" }, formula) + values.map { (n, v) -> "$n = ${exactly(v)}" } + "$x: ${exactly(from)} to ${exactly(to)}"
    private fun exactly(v: Exact) = v.whole()?.toPlainString() ?: "${v.over}/${v.under}"

    /** Where it meets the axis, exactly when that can be written as a fraction. */
    private fun roots(): List<Pair<Double, String>> { val (c, b, a) = parts; if (a == Z) return if (b == Z) emptyList() else (-c / b).let { listOf(it.double to say(it)) }
        val d = b * b - Exact.of(4L) * a * c; if (d < Z) return emptyList(); val two = Exact.of(2L) * a; if (d == Z) return (-b / two).let { listOf(it.double to say(it)) }
        val r = Roots.floor(d.over); val s = Roots.floor(d.under); if (r * r == d.over && s * s == d.under) { val q = Exact.of(r, s); return listOf((-b - q) / two, (-b + q) / two).sorted().map { it.double to say(it) } }
        // The larger one first, and the other through their product, so that nothing is lost between two numbers that are nearly the same.
        val root = Roots.of(d.decimal(java.math.MathContext(40))); val bb = b.decimal(java.math.MathContext(40)); val far = (bb.negate() + (if (bb.signum() > 0) root.negate() else root)).divide(two.decimal(java.math.MathContext(40)), java.math.MathContext(34))
        val near = if (far.signum() == 0) far else (c / a).decimal(java.math.MathContext(40)).divide(far, java.math.MathContext(34)); return listOf(far, near).sorted().map { it.toDouble() to "≈ " + it.setScale(3, java.math.RoundingMode.HALF_EVEN).toPlainString().replace('-', '−') } }

    override val drawn: Drawn by lazy {
        val step = (to - from) / Exact.of(120L); val xs = (0..120).map { from + step * Exact.of(it.toLong()) }; val track = Track(y, xs.map { it.double to at(it).double }); val (c, b, a) = parts; val says = ArrayList<String>(); val marks = ArrayList<Mark>(); val warns = ArrayList<String>()
        fun seen(v: Double) = v >= from.double - 1e-12 && v <= to.double + 1e-12
        if (a != Z) { val h = -b / (Exact.of(2L) * a); val k = at(h); says += "It opens ${if (a > Z) "upward" else "downward"}. Its ${if (a > Z) "lowest" else "highest"} point is at ${equal(x, say(h))}, ${equal(y, say(k))}."; if (seen(h.double)) marks += Mark(h.double, k.double, if (a > Z) "lowest" else "highest") }
        else if (b != Z) says += "It is a straight line. $y ${if (b > Z) "rises" else "falls"} by ${say(if (b > Z) b else -b)} for each step of 1 in $x." else says += "It is a level line at ${equal(y, say(c))}."
        val meets = roots(); if (a == Z && b == Z) { if (c == Z) says += "It lies on the $x axis everywhere." else says += "It never meets the $x axis." } else when (meets.size) { 0 -> says += "It never meets the $x axis."; 1 -> says += "It ${if (a == Z) "crosses" else "touches"} the $x axis at ${equal(x, meets[0].second)}."; else -> says += "It crosses the $x axis at ${equal(x, meets[0].second)} and ${equal(x, meets[1].second)}." }
        if (a != Z || b != Z) { says += "It crosses the $y axis at ${equal(y, say(c))}."; meets.filter { seen(it.first) }.forEach { marks += Mark(it.first, 0.0, equal(x, it.second)) } }
        val hidden = meets.count { !seen(it.first) } + if (a != Z && !seen((-b / (Exact.of(2L) * a)).double)) 1 else 0; if (hidden > 0) warns += "Part of this lies outside the axis shown. Zoom out to see it."
        val ys = track.points.mapNotNull { it.second }; val low = minOf(ys.min(), 0.0); val high = maxOf(ys.max(), 0.0); val room = ((high - low) * 0.06).let { if (it == 0.0) 1.0 else it }
        val across = axis(from.double, to.double, x); val few = (0..10).map { from + (to - from) / Exact.of(10L) * Exact.of(it.toLong()) }
        Drawn(listOf(track), marks, emptyList(), across, axis(low - room, high + room, y), listOf(listOf(x, y)) + few.map { listOf(say(it), say(at(it))) }, says, warns)
    }

    companion object {
        private const val TOO_FAR = "Folio draws straight lines and parabolas, so nothing beyond the square of one letter."
        private val FAR = Exact.of(1_000_000L)
        /** The sign for “times” that people leave out: 2x, ax², 3(x + 1). */
        private fun spelled(t: String, x: String): String = t.replace(Regex("""\^\s*2(?!\d)"""), "²").replace("·", "×").replace("*", "×").replace(Regex("""\\cdot"""), "×")
            .let { s -> var r = s; repeat(3) { r = r.replace(Regex("""(?<![\p{L}])([\p{L}])(?=${Regex.escape(x)}(?![\p{L}]))""")) { m -> m.value + " × " }.replace(Regex("""([\d)²])\s*(?=[\p{L}(])"""), "$1 × ").replace(Regex("""([\p{L}])\s+(?=${Regex.escape(x)}(?![\p{L}]))"""), "$1 × ").replace(Regex("""([\p{L}])\s*\((?!\s*\))"""), "$1 × (").replace(Regex("""×\s*×"""), "×") }; r }
        private val head = Regex("""^\s*(?:([a-zA-Z])\s*\(\s*([a-zA-Z])\s*\)|([a-zA-Z]))\s*=\s*(.+)$""")
        /** A line of handwriting or type that is a curve, with every letter but the one along the axis set to 1 until a person gives it a value. */
        fun from(line: String): Graph? = runCatching { val m = head.matchEntire(line.trim().replace('−', '-').replace('–', '-')) ?: return null; val x = m.groupValues[2].ifEmpty { "x" }; if (m.groupValues[3] == x || !Regex("(?<![\\p{L}])[\\p{L}]?" + x + "(?![\\p{L}])").containsMatchIn(m.groupValues[4])) return null; read(listOf(line.trim()), true) }.getOrNull()
        fun read(lines: List<String>, guess: Boolean = false): Graph {
            val values = LinkedHashMap<String, Exact>(); var title = ""; var range: Pair<Exact, Exact>? = null; var main: MatchResult? = null; var named: String? = null
            for (l in lines) { val one = Regex("""^([\p{L}])\s*=\s*(-?[\d./ ]+)$""").matchEntire(l); val r = Regex("""^([a-zA-Z])\s*:\s*(\S+)\s*(?:to|\.\.|–|until)\s*(\S+)$""").matchEntire(l)
                when { l.lowercase().startsWith("title:") -> title = Reader.clean(words(l).second).take(120); r != null -> { named = r.groupValues[1]; range = number(r.groupValues[2]) to number(r.groupValues[3]) }
                    one != null && main != null -> values[one.groupValues[1]] = number(one.groupValues[2]); main == null -> main = head.matchEntire(l) ?: throw Refused("Write the relation first, like y = a x² + b x + c."); else -> throw Refused("Folio cannot read “${l.take(40)}” here.") } }
            val m = main ?: throw Refused("Write the relation first, like y = a x² + b x + c."); val x = m.groupValues[2].ifEmpty { named ?: "x" }; val y = m.groupValues[1].ifEmpty { m.groupValues[3] }; if (x == y) throw Refused("The two axes need two letters.")
            val right = spelled(m.groupValues[4], x); val letters = Regex("""\p{L}+""").findAll(right).map { it.value }.toList().distinct(); letters.firstOrNull { it.length > 1 }?.let { throw Refused("Folio reads “$it” as a word. Use one letter for each value.") }
            if (y in letters) throw Refused("Put $y alone on the left."); if (letters.size > 7) throw Refused("That is more letters than a figure can hold.")
            // Either every letter has a value or none has, and then each starts at 1.
            val given = values.isNotEmpty(); for (n in letters) if (n != x && n !in values) { if (!guess && given) throw Refused("Give $n a value, like $n = 1."); values[n] = ONE }
            val term = Formula.read("value = $right", letters.toSet()).term; val (a, b) = range ?: (Exact.of(-5L) to Exact.of(5L))
            return Graph("$y${if (m.groupValues[1].isEmpty()) "" else "($x)"} = $right", term, x, y, letters.filter { it != x }.associateWith { values.getValue(it) }, a, b, title).let { g -> g.copy(); g.drawn; g } }
    }
}

/** Successes out of attempts, by kind and by who. Both ways of putting them together are shown, because they answer different questions. */
class Rates private constructor(override val title: String, private val of: String, private val kinds: List<String>, private val rows: List<Pair<String, List<Pair<Long, Long>>>>) : Live() {
    override val kind get() = "rates"
    override val tex get() = ""
    private fun key(i: Int, k: Int, total: Boolean) = "${rows[i].first}/${kinds[k]}/" + if (total) "of" else "n"
    override val controls: List<Control> get() = rows.flatMapIndexed { i, (who, cells) -> cells.flatMapIndexed { k, (n, t) -> listOf(Control(key(i, k, false), "$who, ${kinds[k]}", Exact.of(n), Z, Exact.of(t), ONE, true), Control(key(i, k, true), "$who, ${kinds[k]}, out of", Exact.of(t), Exact.of(n), Exact.of(maxOf(20L, t * 2)), ONE, true)) } }
    override fun with(name: String, value: Exact): Live { val v = value.whole()?.let { runCatching { it.longValueExact() }.getOrNull() } ?: throw Refused("Counts are whole numbers.")
        for (i in rows.indices) for (k in kinds.indices) for (total in listOf(false, true)) if (name == key(i, k, total)) { val (n, t) = rows[i].second[k]; val cell = if (total) n to v else v to t
            return Rates(title, of, kinds, rows.mapIndexed { r, row -> if (r != i) row else row.first to row.second.mapIndexed { c, old -> if (c == k) check(cell) else old } }) }
        throw Refused("That count is not in this figure.") }
    override fun lines() = listOfNotNull(title.takeIf { it.isNotBlank() }?.let { "title: $it" }, of.takeIf { it.isNotBlank() }?.let { "of: $it" }) + rows.map { (who, c) -> "$who: " + c.mapIndexed { k, (n, t) -> "${kinds[k]} $n/$t" }.joinToString(", ") }
    private fun rate(i: Int, k: Int) = rows[i].second[k].let { (n, t) -> if (t == 0L) null else Exact.of(n) / Exact.of(t) }
    override val offer get() = "Compare these counts"
    override val name get() = title.ifBlank { of.ifBlank { "Counts by kind" }.replaceFirstChar { it.uppercase() } }
    val counts: List<Pair<String, List<Pair<Long, Long>>>> get() = rows
    override fun given() = if (of.isBlank()) "Counts by kind" else "Counts by kind: $of"
    fun pooled(i: Int): Exact? = rows[i].second.let { c -> val t = c.sumOf { it.second }; if (t == 0L) null else Exact.of(c.sumOf { it.first }) / Exact.of(t) }
    fun even(i: Int): Exact? = kinds.indices.map { rate(i, it) }.let { r -> if (r.any { it == null }) null else r.fold(Z) { a, b -> a + b!! } / Exact.of(kinds.size.toLong()) }
    /** Who is ahead with these rates: one name, several that are level, or nobody when a rate is missing. */
    private fun ahead(r: List<Exact?>): List<Int> = if (r.any { it == null }) emptyList() else r.filterNotNull().max().let { m -> r.indices.filter { r[it] == m } }
    private fun tell(r: List<Exact?>): String { val top = ahead(r); fun list(of: List<Int>) = of.map { rows[it].first }.let { if (it.size < 2) it.joinToString("") else it.dropLast(1).joinToString(", ") + " and " + it.last() }
        fun at(i: Int) = share(r[i]!!)
        return if (top.size == rows.size) "${list(top)} are level at ${at(top[0])}" else "${list(top)} ${if (top.size == 1) "is" else "are"} ahead with ${at(top[0])}, against " + r.indices.filter { it !in top }.joinToString(" and ") { (if (rows.size > 2) rows[it].first + " " else "") + at(it) } }

    override val drawn: Drawn by lazy {
        val by = kinds.indices.map { k -> rows.indices.map { rate(it, k) } }; val all = rows.indices.map { pooled(it) }; val same = rows.indices.map { even(it) }; val says = ArrayList<String>(); val warns = ArrayList<String>()
        kinds.forEachIndexed { k, name -> if (by[k].none { it == null }) says += "${name.replaceFirstChar { it.uppercase() }}: ${tell(by[k])}." else warns += "There are no attempts for ${rows[by[k].indexOfFirst { it == null }].first} in $name, so there is no rate." }
        if (all.none { it == null }) says += "Everything put together: ${tell(all)}. This asks what share of the attempts each one really had went well."
        if (same.none { it == null }) says += "Each kind counted the same: ${tell(same)}. This asks how they compare on an equal mix."
        val within = by.map(::ahead); val first = within.firstOrNull()?.singleOrNull(); val mix = rows.map { (_, c) -> c.sumOf { it.second }.let { t -> c.map { if (t == 0L) Z else Exact.of(it.second) / Exact.of(t) } } }
        if (first != null && within.all { it == listOf(first) } && ahead(all).let { it.isNotEmpty() && first !in it }) says += "${rows[first].first} is ahead in every kind and behind on everything together. Both are right: their attempts are mixed differently. " + rows.indices.joinToString(", ") { "${share(mix[it][0])} of ${rows[it].first}’s were ${kinds[0]}" } + "."
        warns += "These are counts. They do not say why one did better, or that one caused it."
        val names = kinds + listOf("together", "equal mix"); val tracks = rows.mapIndexed { i, (who, _) -> Track(who, (by.map { it[i] } + all[i] + same[i]).mapIndexed { x, v -> x.toDouble() to v?.let { it.double * 100 } }) }
        val table = listOf(listOf("") + kinds + listOf("Together", "Equal mix")) + rows.mapIndexed { i, (who, c) -> listOf(who) + c.mapIndexed { k, (n, t) -> "$n/$t" + (rate(i, k)?.let { " · " + share(it) } ?: "") } + listOf(c.sumOf { it.first }.toString() + "/" + c.sumOf { it.second } + (all[i]?.let { " · " + share(it) } ?: ""), same[i]?.let { share(it) } ?: "none") }
        Drawn(tracks, emptyList(), names, Axis(-0.5, names.size - 0.5, names.indices.map { it.toDouble() }), Axis(0.0, 100.0, listOf(0.0, 20.0, 40.0, 60.0, 80.0, 100.0), of), table, says, warns, true)
    }
    companion object {
        private fun check(c: Pair<Long, Long>) = c.also { (n, t) -> if (n < 0 || t < 0) throw Refused("A count cannot be below 0."); if (n > t) throw Refused("$n out of $t cannot be. Check the two counts."); if (t > 1_000_000_000_000L) throw Refused("That count is too large for this figure.") }
        fun read(lines: List<String>): Rates { var title = ""; var of = ""; var kinds: List<String>? = null; val rows = ArrayList<Pair<String, List<Pair<Long, Long>>>>()
            for (l in lines) { val (k, v) = words(l); if (k == "title" && rows.isEmpty()) { title = Reader.clean(v).take(120); continue }; if (k == "of" && rows.isEmpty()) { of = Reader.clean(v).take(60); continue }; val who = Reader.clean(l.substringBefore(':')).take(40)
                val cells = v.split(Regex(",(?!\\d{3}(?!\\d))")).map { c -> Regex("""^(.+?)\s+([\d,]+)\s*(?:/|of|out of)\s*([\d,]+)$""").matchEntire(c.trim()) ?: throw Refused("Write each row like A: easy 9/10, difficult 54/90.") }; fun n(s: String) = s.replace(",", "").toLongOrNull() ?: throw Refused("“$s” is not a count.")
                val names = cells.map { Reader.clean(it.groupValues[1]).take(30) }; if (who.isBlank() || names.toSet().size != names.size || rows.any { it.first == who }) throw Refused("Every row and every kind needs a name of its own."); if (kinds == null) kinds = names else if (kinds.toSet() != names.toSet()) throw Refused("$who has other kinds than ${rows[0].first}. They can only be compared kind by kind.")
                rows += who to kinds.map { k2 -> cells[names.indexOf(k2)].let { check(n(it.groupValues[2]) to n(it.groupValues[3])) } } }
            if (rows.size !in 2..5 || (kinds?.size ?: 0) !in 2..6) throw Refused("This compares two to five rows over two to six kinds."); return Rates(title, of, kinds!!, rows).also { it.drawn } }
    }
}

/** softmax(q·Kᵀ / √d): how much of one word’s attention goes to each of the others, with and without the division. */
class Attention private constructor(override val title: String, private val size: Exact, private val words: List<String>, private val scores: List<Exact>?, private val query: List<Exact>?, private val keys: List<List<Exact>>?, private val seed: Long?) : Live() {
    override val kind get() = "attention"
    override val tex get() = "\\mathrm{softmax}\\left(\\frac{Q K^\\top}{\\sqrt{d_k}}\\right)"
    private val n = size.whole()!!.toInt()
    val dimension get() = n
    val undivided: List<Double> get() = softmax(raw)
    val divided: List<Double> get() = softmax(raw.map { it / sqrt(n.toDouble()) })
    /** What the query and each key give when multiplied and added up. */
    val raw: List<Double> = scores?.map { it.double } ?: query?.let { q -> keys!!.map { k -> q.zip(k).fold(Z) { a, (x, y) -> a + x * y }.double } } ?: random(seed!!, n, words.size)
    override val controls: List<Control> get() = listOf(Control("size", "Numbers in each key, dₖ", size, ONE, Exact.of(MOST.toLong()), ONE, true)).filter { query == null } + (scores?.mapIndexed { i, v -> Control("score ${i + 1}", "Score of ${words[i]}", v, minOf(Exact.of(-10L), v), maxOf(Exact.of(10L), v), Exact.of("0.1")) } ?: emptyList()) + (seed?.let { listOf(Control("seed", "Set of numbers", Exact.of(it), ONE, Exact.of(999L), ONE, true)) } ?: emptyList())
    override fun with(name: String, value: Exact): Live = when { name == "size" && query == null -> Attention(title, sized(value), words, scores, null, null, seed); name == "seed" && seed != null -> Attention(title, size, words, null, null, null, whole(value, 1, 999_999, "The set")); name.startsWith("score ") && scores != null -> { val i = name.substringAfter(' ').toInt() - 1; if (i !in scores.indices) throw Refused("There is no such score."); Attention(title, size, words, scores.toMutableList().also { it[i] = bound(value) }, null, null, null) }; else -> throw Refused("That value is not in this figure.") }
    override fun lines() = listOfNotNull(title.takeIf { it.isNotBlank() }?.let { "title: $it" }, "size: $n", "words: " + words.joinToString(", "), scores?.let { "scores: " + it.joinToString(", ", transform = ::plain) }, query?.let { "query: " + it.joinToString(", ", transform = ::plain) }, keys?.let { k -> "keys: " + k.joinToString("; ") { it.joinToString(", ", transform = ::plain) } }, seed?.let { "seed: $it" })
    override val offer get() = "Try softmax(QKᵀ/√dₖ) with numbers"
    override val name get() = title.ifBlank { "softmax(QKᵀ/√dₖ)" }
    override fun given() = "softmax(QKᵀ/√dₖ) with dₖ = $n" + (seed?.let { ", made-up numbers, set $it" } ?: "")
    private fun plain(v: Exact) = v.whole()?.toPlainString() ?: "${v.over}/${v.under}"

    override val drawn: Drawn by lazy {
        val root = sqrt(n.toDouble()); val bare = undivided; val scaled = divided; val says = ArrayList<String>(); val warns = ArrayList<String>(); fun pc(v: Double) = fraction(v * 100, 1) + "%"
        val top = raw.indices.maxBy { raw[it] }
        if (raw.toSet().size == 1) says += "All scores are the same, so each word gets the same share, ${pc(bare[0])}, divided or not." else { val first = raw.indices.filter { raw[it] == raw[top] }.map { "“${words[it]}”" }
            says += (if (first.size == 1) "The largest score belongs to ${first[0]}. It gets " else "The largest scores belong to ${first.dropLast(1).joinToString(", ")} and ${first.last()}. Each gets ") + "${pc(bare[top])} of the attention without the division and ${pc(scaled[top])} after dividing by √$n ${if (root == Math.floor(root)) "=" else "≈"} ${if (root == Math.floor(root)) root.toLong() else fraction(root, 3)}."
            if (n == 1) says += "√1 is 1, so dividing changes nothing here." else if (bare[top] > 0.999) says += "Without the division nearly everything goes to one word. The others then hardly change while a model is trained." }
        when { scores != null -> warns += "The scores stay as they are here and only the divisor changes. In a model the scores grow with dₖ too, so this does not show what dₖ does by itself."
            seed != null -> { says += "If every number in the query and the keys has mean 0 and spread 1 and they do not depend on each other, the scores have a spread of √dₖ, here ${fraction(root, 2)}. The division brings that back to 1."; warns += "These numbers are made up, set $seed, and the same on every device. They are no measurement of a real model." }
            else -> warns += "One query and ${keys!!.size} keys. A model has many, and learns the numbers." }
        val names = words; val table = listOf(listOf("Word", "Score", "Score / √$n", "Share without", "Share divided")) + raw.indices.map { listOf(words[it], fraction(raw[it], 3), fraction(raw[it] / root, 3), fraction(bare[it], 6), fraction(scaled[it], 6)) }
        Drawn(listOf(Track("without dividing", bare.mapIndexed { i, v -> i.toDouble() to v * 100 }), Track("divided by √dₖ", scaled.mapIndexed { i, v -> i.toDouble() to v * 100 })), emptyList(), names, Axis(-0.5, names.size - 0.5, names.indices.map { it.toDouble() }, "word looked at"), Axis(0.0, 100.0, listOf(0.0, 20.0, 40.0, 60.0, 80.0, 100.0), "share of attention"), table, says, warns, true)
    }
    companion object {
        const val MOST = 4096
        /** Taken from the largest first, so that no score is too large for it. */
        fun softmax(v: List<Double>): List<Double> { val m = v.max(); val e = v.map { exp(it - m) }; val s = e.sum(); return e.map { it / s } }
        private fun whole(v: Exact, low: Long, high: Long, what: String): Long = v.whole()?.let { runCatching { it.longValueExact() }.getOrNull() }?.takeIf { it in low..high } ?: throw Refused("$what is a whole number from $low to ${"%,d".format(Locale.ROOT, high)}.")
        private fun sized(v: Exact): Exact = Exact.of(whole(v, 1, MOST.toLong(), "dₖ"))
        private fun bound(v: Exact) = if (v > Exact.of(1_000_000L) || v < Exact.of(-1_000_000L)) throw Refused("Folio takes scores up to 1,000,000.") else v
        /** Made up with SplitMix64 and Box–Muller, so that a set is the same on every device. StrictMath keeps the last digit the same too. */
        private fun random(seed: Long, n: Int, count: Int): List<Double> { var state = seed * 0x5DEECE66DL + 11
            fun next(): Double { state += -0x61c8864680b583ebL; var z = state; z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L; z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L; z = z xor (z ushr 31); return ((z ushr 11) + 0.5) / 9007199254740992.0 }
            fun normal() = StrictMath.sqrt(-2 * StrictMath.log(next())) * StrictMath.cos(2 * Math.PI * next())
            val q = DoubleArray(n) { normal() }; return List(count) { var s = 0.0; for (i in 0 until n) s += q[i] * normal(); s } }
        fun read(lines: List<String>): Attention { val m = lines.associate { words(it) }; val unknown = m.keys - setOf("title", "size", "d", "dk", "words", "scores", "query", "keys", "seed"); if (unknown.isNotEmpty()) throw Refused("Folio cannot read “${unknown.first().take(30)}” here.")
            fun list(s: String) = s.split(',').filter { it.isNotBlank() }.map { bound(number(it)) }
            val scores = m["scores"]?.let(::list); val query = m["query"]?.let(::list); val keys = m["keys"]?.split(';')?.filter { it.isNotBlank() }?.map(::list); val given = m["size"] ?: m["d"] ?: m["dk"]
            if (listOfNotNull(scores, query, m["seed"]).size != 1 || (query == null) != (keys == null)) throw Refused("Give scores, or one query with its keys, or a seed for made-up numbers.")
            val size = sized(number(given ?: query?.size?.toString() ?: throw Refused("Give the size of a key, like size: 4.")))
            if (query != null) { val d = size.whole()!!.toInt(); if (query.size != d) throw Refused("The query has ${query.size} numbers and dₖ is $d."); keys!!.forEachIndexed { i, k -> if (k.size != d) throw Refused("Key ${i + 1} has ${k.size} numbers and the query has $d. They can only be multiplied when both have the same.") } }
            val named = m["words"]?.split(',')?.map { Reader.clean(it).take(24) }?.filter { it.isNotBlank() }; val count = scores?.size ?: keys?.size ?: named?.size ?: 5; if (count !in 2..12) throw Refused("This shows two to twelve words."); if (named != null && named.size != count) throw Refused("There are ${named.size} words for $count scores.")
            val words = (named ?: List(count) { "word ${it + 1}" }).let { w -> w.mapIndexed { i, t -> if (w.take(i).contains(t)) "$t (${w.take(i).count { it == t } + 1})" else t } }
            return Attention(Reader.clean(m["title"].orEmpty()).take(120), size, words, scores, query, keys, m["seed"]?.let { whole(number(it), 1, 999_999, "The set") }).also { it.drawn } }
    }
}
