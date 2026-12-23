package folio.answer

import folio.compute.*
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * What Folio can say about a section by itself, without asking any model: whether quoted words stand in the source that is
 * named, whether its numbers do, and whether a sum comes out. None of this says that a claim is true. A tick is given only for
 * what was found; whatever is not certain is left open.
 */
data class Remark(val kind: Kind, val text: String) {
    enum class Kind { /** Folio looked and found it. */ FOUND, /** Nothing to compare with; the reader decides. */ OPEN, /** It does not match. */ TROUBLE }
}

object Check {
    private val quoted = Regex("[\"“]([^\"“”]{4,400})[\"”]")
    /** Digits with their thousands, grouped as 1,250,000 or as 12,50,000, and their decimals, also without the zero in front: .05. */
    private const val GROUPED = """(?:(?:\d{1,2}(?:,\d{2})+,\d{3}(?!\d)|\d+(?:,\d{3})*)(?:\.\d+)?|\.\d+)"""
    private val number = Regex("""(?<![\p{L}\d.,])[-−]?$GROUPED(?:\s?%|\s+per\s?cent(?:age points?)?|\s+points?\b)?""", RegexOption.IGNORE_CASE)
    private fun flat(t: String) = t.replace(Regex("[\\s\\u00a0]+"), " ").replace('’', '\'').replace('‘', '\'').replace('−', '-').trim().trim('.', ',', ';').lowercase()
    /** Whole words and whole numbers only: “significant” does not stand in “insignificant”, nor 5% in 35%. */
    private fun stands(words: String, inside: String): Boolean { var at = inside.indexOf(words); while (at >= 0) { val a = inside.getOrNull(at - 1); val z = inside.getOrNull(at + words.length); val first = words.first(); val last = words.last()
        fun joined(x: Char?, y: Char) = x != null && x.isLetterOrDigit() && y.isLetterOrDigit()
        // "3.5" does not contain the number 5, and "1,200" does not contain 200.
        val cut = first.isDigit() && a != null && a in ".,-" && inside.getOrNull(at - 2)?.isDigit() == true || last.isDigit() && z != null && z in ".," && inside.getOrNull(at + words.length + 1)?.isDigit() == true
        if (!joined(a, first) && !joined(z, last) && !cut) return true; at = inside.indexOf(words, at + 1) }
        return false }
    private val digits = Regex("""[-−]?$GROUPED"""); private val token = Regex(Figures.TOKEN)
    private fun written(t: String): BigDecimal = digits.find(t)!!.value.replace(",", "").replace('−', '-').toBigDecimal()
    private fun value(t: String) = written(t).stripTrailingZeros()
    private fun show(v: BigDecimal) = v.stripTrailingZeros().toPlainString().replace('-', '−')
    private fun share(t: String) = '%' in t || Regex("per\\s?cent", RegexOption.IGNORE_CASE).containsMatchIn(t)

    fun cites(text: String): List<String> = Answer.CITE.findAll(text).flatMap { it.groupValues[1].uppercase().split(Regex("[,;]\\s*")) }.map { it.trim() }.distinct().toList()

    /** The material an answer rests on, made ready once for all its sections. */
    class Ground(val sources: List<Source>, val about: String) {
        internal class Text(val flat: String, numbers: List<Pair<BigDecimal, Boolean>>) { val all = numbers.map { it.first }.toSet(); /** Only percentages, few enough that a difference of two means something. */ val shares = numbers.filter { it.second }.map { it.first }.distinct().let { if (it.size <= 12) it else emptyList() } }
        private fun text(t: String) = Text(flat(t), number.findAll(t).take(4000).map { value(it.value) to share(it.value) }.toList())
        internal val by = sources.associate { it.alias.uppercase() to text(it.text) }; internal val own = text(about); internal val known = sources.associateBy { it.alias.uppercase() }
    }
    fun ground(a: Answer, also: String = a.about) = Ground(a.sources, also)

    /** Remarks on one section, the most serious first. */
    fun of(answer: Answer, s: Section, g: Ground = ground(answer)): List<Remark> {
        if (s.now.by != By.MODEL || s.heading) return if (s.now.by == By.PERSON) sums(s) else emptyList()
        val out = ArrayList<Remark>(); val words = s.words; val named = cites(words)
        val lost = named.filter { it !in g.known }; if (lost.isNotEmpty()) out += Remark(Remark.Kind.TROUBLE, "Names ${lost.joinToString(" and ")}, which was not sent")
        val sent = named.mapNotNull(g.known::get)
        // What the person selected counts only where no source is named, or where it is the one that is named.
        val texts = if (sent.isEmpty()) g.by.values + g.own else sent.map { g.by.getValue(it.alias.uppercase()) } + (if (sent.any { it.own }) listOf(g.own) else emptyList())
        val part = (sent.ifEmpty { answer.sources }).any { it.url.isNotEmpty() }; val where = if (sent.isEmpty()) "what was sent" else sent.joinToString(" or ") { it.alias }
        val quotes = quoted.findAll(words).map { it.groupValues[1] }.toList() + s.now.blocks.filter { it.part == Part.QUOTE && '"' !in it.text && '“' !in it.text }.map { Answer.CITE.replace(it.text, "").trim().trim('—', '-', ' ') }
        val checked = quotes.map { it to flat(it) }.filter { it.second.length >= 4 }; val wrong = checked.filter { (_, f) -> texts.none { stands(f, it.flat) } }
        // Of a page on the internet only a part came along, so what is missing there is not called wrong.
        if (wrong.isNotEmpty() && part) out += Remark(Remark.Kind.OPEN, "“${short(wrong[0].first)}” is not in the part of the page Folio received. Open it to check")
        else if (wrong.isNotEmpty()) out += Remark(Remark.Kind.TROUBLE, "“${short(wrong[0].first)}” does not stand in $where")
        else if (checked.isNotEmpty() && answer.sources.isNotEmpty()) out += Remark(Remark.Kind.FOUND, if (checked.size == 1) "The quotation stands there word for word" else "All ${checked.size} quotations stand there word for word")
        out += sums(s)
        if (answer.grounded && s.now.blocks.none { it.part == Part.CODE || it.part == Part.EXAMPLE || it.part == Part.QUESTION }) {
            out += numbers(s, texts, where, part)
            if (named.isEmpty() && s.now.blocks.any { it.part == Part.TEXT || it.part == Part.LIST || it.part == Part.TABLE } && words.length > 60) out += Remark(Remark.Kind.OPEN, "Names no source")
        }
        for (b in s.now.blocks) if (b.part == Part.LIVE) { out += if (Live.of(b) != null) Remark(Remark.Kind.FOUND, "Every number in this figure is worked out by Folio") else Remark(Remark.Kind.TROUBLE, "This figure cannot be worked out")
            if (s.now.by == By.MODEL) out += Remark(Remark.Kind.OPEN, "The values it starts with are the model’s") }
            else if (b.part == Part.CODE && b.items.firstOrNull()?.text in Live.KINDS) out += Remark(Remark.Kind.TROUBLE, "No figure: " + (runCatching { Live.read(b.items[0].text, b.text.lines()); "" }.exceptionOrNull() as? folio.compute.Refused)?.why.orEmpty().ifBlank { "Folio cannot read it." })
        return out.distinct().sortedBy { when (it.kind) { Remark.Kind.TROUBLE -> 0; Remark.Kind.OPEN -> 1; else -> 2 } }
    }
    private fun short(t: String) = t.trim().let { if (it.length <= 60) it else it.take(57).trimEnd() + "…" }

    /**
     * Numbers that stand in no source. The difference of two is accepted only where it can be meant: both stand in the section,
     * or both are among the few percentages of one source and the section speaks of points or per cent.
     */
    private fun numbers(s: Section, texts: List<Ground.Text>, where: String, part: Boolean): List<Remark> {
        val text = s.now.blocks.filter { it.part != Part.CALCULATION && it.part != Part.EQUATION && it.part != Part.LIVE }.joinToString("\n") { b -> if (b.part == Part.CHART) b.rows.drop(1).joinToString("\n") { it.drop(1).joinToString(" ") } else b.words }.replace(Answer.CITE, " ")
        val here = number.findAll(text).take(400).toList(); val mine = here.map { value(it.value) }.toSet(); val out = ArrayList<Remark>(); val missing = ArrayList<String>()
        for (m in here.take(80)) {
            // “€12,50” and “€1.200” each read two ways: unless the source writes the same, Folio says so and does not call it right or wrong.
            val whole = token.find(text, m.range.first)!!.value
            if (Figures.twoWays(whole, price = text.getOrNull(m.range.first - 1).let { it != null && it in "₹€£$" })) { if (texts.none { stands(whole, it.flat) }) out += Remark(Remark.Kind.OPEN, "$whole can be read two ways, so Folio did not check it"); continue }
            val v = value(m.value); if (texts.any { v in it.all || v.negate() in it.all }) continue
            // A short count in running text ("two studies", "3 steps") is not a claim about the data.
            if (m.value.trim().all { it.isDigit() } && v < BigDecimal.TEN) continue
            val after = text.substring(m.range.last + 1, minOf(text.length, m.range.last + 22)).lowercase(); val points = "point" in m.value.lowercase() || after.trimStart().startsWith("percentage point") || after.trimStart().startsWith("point"); val size = v.abs()
            val pair = texts.firstNotNullOfOrNull { t -> t.all.firstOrNull { a -> a in mine && (a - size).stripTrailingZeros().let { it in t.all && it in mine } }?.let { a -> Triple(a, (a - size).stripTrailingZeros(), a in t.shares && (a - size).stripTrailingZeros() in t.shares) }
                ?: (if (points || share(m.value)) t.shares.firstOrNull { a -> (a - size).stripTrailingZeros() in t.shares }?.let { a -> Triple(a, (a - size).stripTrailingZeros(), true) } else null) }
            if (pair == null) { missing += m.value.trim(); continue }
            out += if (share(m.value) && !points && pair.third) Remark(Remark.Kind.TROUBLE, "${show(pair.first)}% − ${show(pair.second)}% is ${show(size)} percentage points, not ${show(size)}%") else Remark(Remark.Kind.FOUND, "${show(size)} is ${show(pair.first)} − ${show(pair.second)}")
        }
        val gone = missing.distinct(); val many = gone.take(3).joinToString(", ") + if (gone.size > 3) " and ${gone.size - 3} more" else ""
        if (gone.isNotEmpty()) out += if (part) Remark(Remark.Kind.OPEN, "$many ${if (gone.size == 1) "is" else "are"} not in the part of the page Folio received") else Remark(Remark.Kind.TROUBLE, "$many ${if (gone.size == 1) "does" else "do"} not stand in $where")
        return out
    }

    /**
     * Every step of "a = b = c" is worked out again here, exactly, with its units. A result may be rounded only as far as it is
     * written. What cannot be read is said to be unchecked, never right.
     */
    private fun sums(s: Section): List<Remark> = s.now.blocks.filter { it.part == Part.CALCULATION }.flatMap { it.text.lines() }.mapNotNull(::sum)
    /** One written sum, step by step. Null when the line is none. */
    fun sum(line: String): Remark? = if ('=' !in line && '≈' !in line) null else listOf(line).map { line ->
        val text = Reader.bare(line).replace(Answer.CITE, "").trim().trimEnd('.'); val sides = text.split('=', '≈').map { it.trim() }.toMutableList(); sides[0] = sides[0].substringAfterLast(':').trim(); val open = Remark(Remark.Kind.OPEN, "Folio cannot work this sum out")
        var last: Amount? = null
        for (i in 0 until sides.size - 1) {
            val left = worth(sides[i]) ?: return@map open; val right = sides[i + 1]; val pointed = Regex("""^([-−]?[.,]?\d[\d.,]*)\s*(?:percentage\s+points?|points?|pp)$""", RegexOption.IGNORE_CASE).find(right)
            // What is left of a whole is a share again: 100% − 28% is 72%, and not 72 points.
            val rest = Regex("""^100(?:\.0+)?\s?%\s*[-−]""").containsMatchIn(sides[i]); val apart = !rest && left.percent && Regex("""[-−]""").containsMatchIn(sides[i].trimStart('-', '−'))
            if (pointed != null) { if (!left.percent) return@map open; val said = written(pointed.value); if (!near(left.number, said)) return@map Remark(Remark.Kind.TROUBLE, "Folio gets ${left.write().removeSuffix("%").trim()} percentage points, not ${pointed.groupValues[1]}"); last = left; continue }
            val got = worth(right) ?: return@map open
            if (left.dims != got.dims) return@map Remark(Remark.Kind.TROUBLE, "Folio gets ${left.write()}, not $right")
            // A number and at most its unit. A raised sign right behind the number is part of the sum: 5² is not 5.
            val alone = Regex("""^[-−]?[\d.,]+(?![\d.,⁰¹²³⁴⁵⁶⁷⁸⁹⁻⁺])\s*\D{0,24}$""").matches(right)
            // 1.2 × 10³ is written to one decimal of its first number, and may be rounded as far.
            val powered = Regex("""^[-−]?[\d.,]+\s*[×*·]\s*10[⁻⁺]?[⁰¹²³⁴⁵⁶⁷⁸⁹]+(?!\d)\D{0,24}$""").matches(right)
            // Both in the unit of the right side, so that 3.2 km is not 3.2 m, and 18 / 72 is 25%.
            val unit = if (got.number.sign != 0) got.value / got.number else null; val mine = if (unit != null) left.value / unit else left.value
            val same = if (alone && digits.containsMatchIn(right)) near(mine, written(right)) else if (powered && got.value.sign != 0 && digits.containsMatchIn(right)) { val said = written(right); near(left.value / (got.value / Exact.of(said)), said) } else left.value == got.value
            if (!same) return@map Remark(Remark.Kind.TROUBLE, "Folio gets ${left.write()}, not ${if (alone) right else right.ifBlank { "this" }}")
            if (apart && got.percent && alone) return@map Remark(Remark.Kind.TROUBLE, "A difference of two percentages is ${show(written(right))} percentage points")
            last = left
        }
        val l = last ?: return@map open; val minus = l.percent && Regex("""[-−]""").containsMatchIn(sides[0].trimStart('-', '−')) && !Regex("""^100(?:\.0+)?\s?%\s*[-−]""").containsMatchIn(sides[0])
        Remark(Remark.Kind.FOUND, "Folio gets the same: " + if (minus) l.write().removeSuffix("%").trim() + " percentage points" else l.write())
    }.single()
    /** Equal, or equal once rounded to the places that were written. */
    private fun near(mine: Exact, said: BigDecimal): Boolean { val m = BigDecimal(mine.over).divide(BigDecimal(mine.under), MathContext(40)); return m.compareTo(said) == 0 || m.setScale(maxOf(0, said.scale()), RoundingMode.HALF_UP).compareTo(said) == 0 && (said.signum() != 0 || m.signum() == 0) }
    /** A sum of plain numbers and units, worked out twice in different ways. Null when it names something or cannot be read. */
    fun worth(sum: String): Amount? = try { val f = Formula.read("value = " + sum.replace('*', '×').replace("\\times", "×")); if (f.term.names().isNotEmpty()) null else Working.alone(f) } catch (_: Refused) { null } catch (_: ArithmeticException) { null } catch (_: IllegalArgumentException) { null }
}
