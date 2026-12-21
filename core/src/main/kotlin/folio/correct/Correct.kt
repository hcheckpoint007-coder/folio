package folio.correct

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * One correction, reviewed everywhere. A quantity in a note is found again by the shape of its line (its words with every number blanked), which line of
 * that shape it is, and which number on the line, so correcting the number itself never loses it. Something Folio made from it (a checklist row, a total,
 * a card, a slide) records that explicitly as a [Use]. The same number written elsewhere is not a use: nothing here ever matches text to text.
 */
@Serializable data class Anchor(val doc: String, val key: String, val value: String)

@Serializable enum class How {
    /** The number is shown as it is, in an action row: it follows the correction. */
    COPY,
    /** A total of the number and a fixed price: recalculated, never edited as text. */
    PRODUCT,
    /** Wording a person may have shaped (a card, a slide): proposed, never applied without review, and flagged when left. */
    REVIEW
}

/** What Folio made from a number: [line] is the whole line as last approved, [field] the part of it that depends on the number. */
@Serializable data class Use(
    val id: String, val from: Anchor, val doc: String, val line: String, val field: String, val how: How, val label: String,
    val factor: String = "", val currency: String = "", val review: Boolean = false, val note: String = "",
)

object Quantities {
    /** A number standing alone: not part of a word or of a code like 4K, and with its own decimals and thousands. */
    private val NUM = Regex("(?<![\\p{L}\\d.,])\\d+(?:,\\d{2,3})*(?:\\.\\d+)?(?![\\p{L}\\d])")
    data class Q(val line: Int, val start: Int, val end: Int, val value: String, val key: String, val text: String)
    fun shape(line: String) = NUM.replace(line.trim().lowercase(), "#").replace(Regex("\\s+"), " ")
    /** Every quantity of [text], each with a key that survives a change to its own value. */
    fun of(text: String): List<Q> {
        val seen = HashMap<String, Int>(); val out = ArrayList<Q>()
        text.lines().forEachIndexed { i, l ->
            val s = shape(l); if (!s.contains('#')) return@forEachIndexed
            val nth = seen.merge(s, 1, Int::plus)!! - 1
            NUM.findAll(l).forEachIndexed { k, m -> out += Q(i, m.range.first, m.range.last + 1, m.value, "${s.hashCode().toString(36)}.$nth#$k", l) }
        }
        return out
    }
    fun find(text: String, key: String) = of(text).firstOrNull { it.key == key }
    /** Numbers of [line] as tokens, never as substrings: 15 is not in 150 or in 1.5. */
    fun tokens(line: String) = NUM.findAll(line).toList()
    /** [line] with the first number equal to [old] replaced by [new], or null if it has no such number. */
    fun swap(line: String, old: String, new: String): String? {
        val m = NUM.findAll(line).firstOrNull { same(it.value, old) } ?: return null
        return line.replaceRange(m.range, new)
    }
    fun same(a: String, b: String): Boolean {
        val x = a.replace(",", "").toBigDecimalOrNull(); val y = b.replace(",", "").toBigDecimalOrNull()
        return if (x == null || y == null) a == b else x.compareTo(y) == 0
    }
    /** [text] with the quantity [key] changed to [value]; the rest of the note, other numbers on the line included, stays as it is. */
    fun retext(text: String, key: String, value: String): String? {
        val q = find(text, key) ?: return null; val lines = text.lines().toMutableList()
        lines[q.line] = lines[q.line].replaceRange(q.start, q.end, value); return lines.joinToString("\n")
    }
}

/** “15 copies at ₹8 each”: the one calculation Folio works out from a written plan without a model. */
object Totals {
    private val AT = Regex("(\\d+(?:\\.\\d+)?)\\s+([\\p{L}][\\p{L} ]{0,30}?)\\s+at\\s+(₹|Rs\\.?\\s?|\\$|€|£)\\s?(\\d+(?:[.,]\\d+)?)\\s+(each|apiece|per \\p{L}+)", RegexOption.IGNORE_CASE)
    data class Total(val quantity: String, val thing: String, val currency: String, val price: String) {
        val field get() = "$quantity × $currency$price = $currency${money(BigDecimal(quantity).multiply(BigDecimal(price.replace(",", ""))))}"
        val line get() = "Total for $thing: $field"
    }
    fun find(line: String) = AT.find(line)?.let { m -> Total(m.groupValues[1], m.groupValues[2].trim(), m.groupValues[3].let { if (it.startsWith("Rs")) "₹" else it }, m.groupValues[4]) }
    fun money(v: BigDecimal): String { val s = v.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        val (whole, frac) = s.split('.').let { it[0] to it.getOrNull(1) }
        return whole.reversed().chunked(3).joinToString(",").reversed().replace("-,", "-") + (frac?.let { ".$it" } ?: "") }
}

object Ripple {
    data class Change(val use: Use, val oldLine: String, val newLine: String, val oldField: String, val newField: String, val reason: String) {
        val needsReview get() = use.how == How.REVIEW
    }
    /** What one correction would change: [unreachable] are uses whose own text could no longer be recomputed; [cycle] means a loop was cut. */
    data class Plan(val anchor: Anchor, val value: String, val changes: List<Change>, val unreachable: List<Use>, val cycle: Boolean)

    /** Every use downstream of [anchor] taking [value], in dependency order, each once. Uses that come from a total follow that total. */
    fun plan(anchor: Anchor, value: String, uses: List<Use>): Plan {
        val out = ArrayList<Change>(); val lost = ArrayList<Use>(); val done = HashSet<String>(); var cycle = false
        val queue = ArrayDeque(listOf(Triple(anchor.doc to anchor.key, anchor.value, value)))
        var steps = 0
        while (queue.isNotEmpty() && steps++ < 256) {
            val (at, old, new) = queue.removeFirst()
            for (u in uses.filter { it.from.doc == at.first && it.from.key == at.second }) {
                if (!done.add(u.id)) { cycle = true; continue }
                val change = when (u.how) {
                    How.COPY, How.REVIEW -> Quantities.swap(u.field, old, new)?.let { f -> Change(u, u.line, u.line.replace(u.field, f), u.field, f,
                        if (u.how == How.COPY) "Uses this number: $old → $new" else "Written from $old. Check the wording before it says $new.") }
                    How.PRODUCT -> runCatching {
                        val price = BigDecimal(u.factor.replace(",", "")); val was = BigDecimal(old.replace(",", "")).multiply(price); val now = BigDecimal(new.replace(",", "")).multiply(price)
                        val f = "$new × ${u.currency}${u.factor} = ${u.currency}${Totals.money(now)}"
                        val d = now.subtract(was); val diff = if (d.signum() < 0) "${u.currency}${Totals.money(d.negate())} less" else "${u.currency}${Totals.money(d)} more"
                        Change(u, u.line, u.line.replace(u.field, f), u.field, f, "Recalculated: ${u.currency}${Totals.money(was)} → ${u.currency}${Totals.money(now)}, $diff").also {
                            queue.addLast(Triple(u.doc to "use:${u.id}", Totals.money(was), Totals.money(now))) }
                    }.getOrNull()
                }
                if (change == null || u.field !in u.line) { lost += u; continue }
                out += change
                if (u.how == How.COPY) queue.addLast(Triple(u.doc to "use:${u.id}", old, new))
            }
        }
        return Plan(anchor, value, out, lost, cycle || queue.isNotEmpty())
    }

    sealed interface Result
    /** Nothing was written: each listed change's line is no longer in its note as it was approved. */
    data class Conflict(val stale: List<Change>) : Result
    data class Applied(val texts: Map<String, String>, val uses: List<Use>) : Result

    /** All of [chosen] or nothing: every target line must still read as approved. Uses not chosen but needing review are flagged, never changed. */
    fun apply(texts: Map<String, String>, plan: Plan, chosen: Set<String>, uses: List<Use>): Result {
        val take = plan.changes.filter { it.use.id in chosen }
        val stale = take.filter { c -> texts[c.use.doc]?.lines()?.contains(c.oldLine) != true }
        if (stale.isNotEmpty()) return Conflict(stale)
        val out = texts.toMutableMap()
        for (c in take) out[c.use.doc] = out.getValue(c.use.doc).lines().map { if (it == c.oldLine) c.newLine else it }.joinToString("\n")
        val byId = take.associateBy { it.use.id }; val left = plan.changes.filter { it.use.id !in chosen }.map { it.use.id }.toSet()
        val now = uses.map { u -> byId[u.id]?.let { c -> u.copy(line = c.newLine, field = c.newField, from = u.from.copy(value = if (u.from.key == plan.anchor.key) plan.value else u.from.value), review = false) }
            ?: if (u.id in left) u.copy(review = true, note = "Still says ${u.field} after ${plan.anchor.value} became ${plan.value}") else u }
        return Applied(out, now)
    }
    /** Takes back [applied] where its new line is still there; returns the lines it could not find, which stay as they are. */
    fun undo(texts: Map<String, String>, applied: List<Change>): Pair<Map<String, String>, List<Change>> {
        val out = texts.toMutableMap(); val missed = ArrayList<Change>()
        for (c in applied) { val t = out[c.use.doc]; if (t == null || c.newLine !in t.lines()) { missed += c; continue }
            out[c.use.doc] = t.lines().map { if (it == c.newLine) c.oldLine else it }.joinToString("\n") }
        return out to missed
    }
}

/** The uses of one library, kept beside its notes so a note's own format never changes. Written whole and swapped in, so a crash leaves the old book. */
class UseBook(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }
    @Synchronized fun all(): List<Use> = runCatching { json.decodeFromString(ListSerializer(Use.serializer()), file.readText()) }.getOrDefault(emptyList())
    @Synchronized fun put(uses: List<Use>) {
        file.parentFile?.mkdirs(); val tmp = File(file.parentFile, file.name + ".new")
        tmp.writeText(json.encodeToString(ListSerializer(Use.serializer()), uses)); if (!tmp.renameTo(file)) { file.delete(); check(tmp.renameTo(file)) }
    }
    @Synchronized fun add(more: List<Use>) { if (more.isNotEmpty()) put(all().filterNot { a -> more.any { it.id == a.id } } + more) }
    fun of(doc: String) = all().filter { it.from.doc == doc }
}
