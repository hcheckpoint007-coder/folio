package folio.correct

import folio.compute.Figures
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
    /** Which number of [field] this is, counted from 0, so two equal numbers on one line are never confused; -1 where there is only one. */ val at: Int = -1,
    /** In a total, this number is the price and [factor] the quantity. */ val price: Boolean = false,
    /** What the source number read when this was last looked at; blank means the value it was made from. */ val seen: String = "",
) { val last get() = seen.ifBlank { from.value } }

/** A kept correction with everything needed to take it back: the number, the changed lines, and each touched link as it was. Survives a restart. */
@Serializable data class Kept(val anchor: Anchor, val value: String, val changes: List<Ripple.Change>, val before: List<Use>)

object Quantities {
    /** A number standing alone: not part of a word or of a code like 4K, and with its own decimals and thousands. Stored links are keyed by it, so it never changes; [cut] and [clear] say what of it is used. */
    private val NUM = Regex("(?<![\\p{L}\\p{Nd}.,])\\p{Nd}+(?:,\\p{Nd}{2,3})*(?:\\.\\p{Nd}+)?(?![\\p{L}\\p{Nd}])")
    data class Q(val line: Int, val start: Int, val end: Int, val value: String, val key: String, val text: String)
    fun shape(line: String) = NUM.replace(line.trim().lowercase(), "#").replace(Regex("${Figures.SPACE}+"), " ")
    private val money = Regex("(?:[₹€£\\$]|\\b(?:rs\\.?|inr|usd|eur|gbp))${Figures.SPACE}?$", RegexOption.IGNORE_CASE)
    /** The number ending at [end] goes on: it is the 12 of 12.5kg or the 1 of 1,500kg, and changing it alone would write a wrong number. */
    fun cut(line: String, end: Int) = line.getOrNull(end).let { it == '.' || it == ',' } && line.getOrNull(end + 1)?.isDigit() == true
    /** The number is whole and has one reading, which “12,50” and “€1.200” do not. */
    private fun clear(q: Q) = !cut(q.text, q.end) && Figures.read(q.value, price = priced(q)) != null
    /** Whether [value], written where [q] stands, would read two ways: there it is a price or it is not. */
    fun twoWays(q: Q, value: String) = Figures.read(value, price = priced(q)) == null
    private fun priced(q: Q) = money.containsMatchIn(q.text.take(q.start))
    /** Every quantity of [text] that can be corrected, each with a key that survives a change to its own value. */
    fun of(text: String) = keyed(text).filter(::clear)
    /** Every number of [text] a stored link may stand on, those no longer offered included. */
    fun keyed(text: String): List<Q> {
        val seen = HashMap<String, Int>(); val out = ArrayList<Q>()
        text.lines().forEachIndexed { i, l ->
            val s = shape(l); if (!s.contains('#')) return@forEachIndexed
            val nth = seen.merge(s, 1, Int::plus)!! - 1
            NUM.findAll(l).forEachIndexed { k, m -> out += Q(i, m.range.first, m.range.last + 1, m.value, "${s.hashCode().toString(36)}.$nth#$k", l) }
        }
        return out
    }
    fun find(text: String, key: String) = keyed(text).firstOrNull { it.key == key }
    /** Numbers of [line] as tokens, never as substrings: 15 is not in 150 or in 1.5. */
    fun tokens(line: String) = NUM.findAll(line).toList()
    /** [line] with the first number equal to [old] replaced by [new], or null if it has no such number. */
    fun swap(line: String, old: String, new: String): String? {
        val m = NUM.findAll(line).firstOrNull { same(it.value, old) && !cut(line, it.range.last + 1) } ?: return null
        return line.replaceRange(m.range, new)
    }
    /** [line] with its number at place [at] replaced, where that number still reads [old]; without a place, the first number that does. */
    fun swapAt(line: String, at: Int, old: String, new: String): String? {
        if (at < 0) return swap(line, old, new)
        val m = tokens(line).getOrNull(at)?.takeIf { same(it.value, old) && !cut(line, it.range.last + 1) } ?: return null
        return line.replaceRange(m.range, new)
    }
    fun same(a: String, b: String): Boolean {
        val x = Figures.read(a); val y = Figures.read(b)
        return if (x == null || y == null) a == b else x.compareTo(y) == 0
    }
    /** [text] with the quantity [key] changed to [value]; the rest of the note, other numbers on the line included, stays as it is. Null for a number that is part of a longer one. */
    fun retext(text: String, key: String, value: String): String? {
        val q = find(text, key)?.takeIf { !cut(it.text, it.end) } ?: return null; val lines = text.lines().toMutableList()
        lines[q.line] = lines[q.line].replaceRange(q.start, q.end, value); return lines.joinToString("\n")
    }
}

/** “15 copies at ₹8 each”: the one calculation Folio works out from a written plan without a model. */
object Totals {
    private val AT = Regex("(?<![\\p{Nd}.,])(${Figures.TOKEN})${Figures.SPACE}+([\\p{L}][\\p{L} ]{0,30}?)${Figures.SPACE}+at${Figures.SPACE}+(₹|Rs\\.?${Figures.SPACE}?|\\$|€|£)${Figures.SPACE}?(${Figures.TOKEN})${Figures.SPACE}+(each|apiece|per \\p{L}+)", RegexOption.IGNORE_CASE)
    data class Total(val quantity: String, val thing: String, val currency: String, val price: String) {
        val field get() = "$quantity × $currency$price = $currency${money(Figures.read(quantity, price = true)!!.multiply(Figures.read(price, price = true)!!))}"
        val line get() = "Total for $thing: $field"
    }
    fun find(line: String) = AT.find(line)?.takeIf { unclear(line) == null }?.let { m -> Total(m.groupValues[1], m.groupValues[2].trim(), m.groupValues[3].let { if (it.startsWith("Rs")) "₹" else it }, m.groupValues[4]) }
    /** Where the quantity and the price of [find] stand on the line: a line can hold the same number twice. */
    fun places(line: String): Pair<Int, Int>? = AT.find(line)?.let { it.groups[1]!!.range.first to it.groups[4]!!.range.first }
    /** The number of a written plan that has no single reading, like the 12,50 of “15 copies at €12,50 each”; null where there is none. */
    fun unclear(line: String): String? = AT.find(line)?.let { m -> listOf(m.groupValues[1], m.groupValues[4]).firstOrNull { Figures.read(it, price = true) == null } }
    fun money(v: BigDecimal): String { val s = v.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        val (whole, frac) = s.split('.').let { it[0] to it.getOrNull(1) }
        return whole.reversed().chunked(3).joinToString(",").reversed().replace("-,", "-") + (frac?.let { ".$it" } ?: "") }
}

object Ripple {
    @Serializable data class Change(val use: Use, val oldLine: String, val newLine: String, val oldField: String, val newField: String, val reason: String) {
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
            val (at, sourceOld, new) = queue.removeFirst()
            for (u in uses.filter { it.from.doc == at.first && it.from.key == at.second }) {
                if (!done.add(u.id)) { cycle = true; continue }
                // What this use still says, which is older than the source when it was left for review by an earlier correction.
                val old = if (at.second.startsWith("use:")) sourceOld else u.from.value
                if (Quantities.same(old, new)) continue   // it already says so
                val change = when (u.how) {
                    How.COPY, How.REVIEW -> Quantities.swapAt(u.field, u.at, old, new)?.let { f -> Change(u, u.line, u.line.replace(u.field, f), u.field, f,
                        if (u.how == How.COPY) "Uses this number: $old → $new" else "Written from $old. Check the wording before it says $new.") }
                    How.PRODUCT -> runCatching {
                        // A number that reads two ways gives no total: the link is listed as one that could not be worked out.
                        val other = Figures.read(u.factor, price = true)!!; val was = Figures.read(old, price = true)!!.multiply(other); val now = Figures.read(new, price = true)!!.multiply(other)
                        val f = if (u.price) "${u.factor} × ${u.currency}$new = ${u.currency}${Totals.money(now)}" else "$new × ${u.currency}${u.factor} = ${u.currency}${Totals.money(now)}"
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

    /** One line changed, never its look-alikes: where a line stands more than once, the last, which is where Folio adds what it makes. */
    private fun relined(text: String, old: String, new: String): String { val l = text.lines().toMutableList(); val k = l.lastIndexOf(old); if (k >= 0) l[k] = new; return l.joinToString("\n") }

    /**
     * All of [chosen] or nothing: every target line must still read as approved. Uses not chosen but needing review are flagged, never changed. Other
     * links on a changed line (the price beside a corrected quantity) move with it, so correcting them later still finds the line.
     */
    fun apply(texts: Map<String, String>, plan: Plan, chosen: Set<String>, uses: List<Use>): Result {
        val take = plan.changes.filter { it.use.id in chosen }
        val stale = take.filter { c -> texts[c.use.doc]?.lines()?.contains(c.oldLine) != true }
        if (stale.isNotEmpty()) return Conflict(stale)
        val out = texts.toMutableMap()
        for (c in take) out[c.use.doc] = relined(out.getValue(c.use.doc), c.oldLine, c.newLine)
        val byId = take.associateBy { it.use.id }; val left = plan.changes.filter { it.use.id !in chosen }.map { it.use.id }.toSet()
        val now = uses.map { u ->
            val direct = u.from.doc == plan.anchor.doc && u.from.key == plan.anchor.key
            val moved = byId[u.id]?.let { c -> u.copy(line = c.newLine, field = c.newField, from = if (direct) u.from.copy(value = plan.value) else u.from, review = false, note = "") }
                ?: take.firstOrNull { it.use.doc == u.doc && it.oldLine == u.line }?.let { c -> beside(u, c, plan.value) } ?: u
            val flagged = if (u.id in left) moved.copy(review = true, note = "Still says ${u.field} after ${plan.anchor.value} became ${plan.value}") else moved
            when { !direct -> flagged
                Quantities.same(u.from.value, plan.value) -> flagged.copy(seen = plan.value, review = false, note = "")
                else -> flagged.copy(seen = plan.value) } }
        return Applied(out, now)
    }
    /** [u] stands on the line [c] changed: the same line, with its own number untouched. */
    private fun beside(u: Use, c: Change, value: String): Use {
        val field = when { u.field == c.oldField -> c.newField; u.field in c.newLine -> u.field; else -> return u.copy(line = c.newLine, field = c.newLine) }
        return u.copy(line = c.newLine, field = field, factor = if (u.how == How.PRODUCT && c.use.how == How.PRODUCT && u.price != c.use.price) value else u.factor)
    }
    /** Takes back [applied] where its new line is still there; returns the lines it could not find, which stay as they are. */
    fun undo(texts: Map<String, String>, applied: List<Change>): Pair<Map<String, String>, List<Change>> {
        val out = texts.toMutableMap(); val missed = ArrayList<Change>()
        for (c in applied.asReversed()) { val t = out[c.use.doc]; if (t == null || c.newLine !in t.lines()) { missed += c; continue }
            out[c.use.doc] = relined(t, c.newLine, c.oldLine) }
        return out to missed
    }

    /**
     * Links brought up to date with what the notes say now. A number whose line moved because a similar line was added is found again, where exactly
     * one such line has its value. A correction taken back with the ordinary Undo gives its links back too, and nothing stays flagged for a number
     * that reads as it did. [numbers] is a note's text for its numbers, [words] its typed text; null for a note that is gone.
     */
    fun settle(uses: List<Use>, kept: Kept?, numbers: (String) -> String?, words: (String) -> String?): List<Use> {
        val read = HashMap<String, List<Quantities.Q>?>(); fun of(doc: String) = read.getOrPut(doc) { numbers(doc)?.let(Quantities::keyed) }
        val undone = kept != null && of(kept.anchor.doc)?.firstOrNull { it.key == kept.anchor.key }?.let { Quantities.same(it.value, kept.anchor.value) } == true
        val back = if (undone) kept!!.before.associateBy { it.id } else emptyMap()
        return uses.map { u0 ->
            val b = back[u0.id]; val lines = b?.let { words(it.doc)?.lines() }
            val u = if (b != null && lines != null && b.line in lines && (u0.line == b.line || u0.line !in lines)) b else u0
            if (u.from.key.startsWith("use:")) return@map u
            val qs = of(u.from.doc) ?: return@map u; val here = qs.firstOrNull { it.key == u.from.key }
            if (here != null && Quantities.same(here.value, u.last)) return@map u
            val shape = u.from.key.substringBefore('.'); val place = u.from.key.substringAfter('#')
            val again = qs.filter { it.key.substringBefore('.') == shape && it.key.substringAfter('#') == place && Quantities.same(it.value, u.last) }
            when { again.size == 1 -> u.copy(from = u.from.copy(key = again.single().key))
                here == null -> u
                Quantities.same(here.value, u.from.value) -> u.copy(review = false, note = "", seen = "")
                // The number was changed by hand: what was made from it is out of date, and says so.
                else -> u.copy(review = true, seen = here.value, note = "Still says ${u.field} after ${u.last} became ${here.value}") }
        }
    }
}

/** The uses of one library, kept beside its notes so a note's own format never changes. Written whole and swapped in, so a crash leaves the old book. */
class UseBook(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }
    private val undoFile = File(file.path + ".kept")
    /** Every link. A book that cannot be read is set aside whole, never written over. */
    @Synchronized fun all(): List<Use> { if (!file.exists()) return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(Use.serializer()), file.readText()) }.getOrElse {
            file.renameTo(File(file.path + ".unreadable-" + System.currentTimeMillis())); emptyList() } }
    /** The last kept correction, for one Undo, also after a restart. */
    @Synchronized fun kept(): Kept? = if (!undoFile.exists()) null else runCatching { json.decodeFromString(Kept.serializer(), undoFile.readText()) }.getOrNull()
    @Synchronized fun keep(k: Kept?) { if (k == null) { undoFile.delete(); return }
        undoFile.parentFile?.mkdirs(); val tmp = File(undoFile.path + ".new"); tmp.writeText(json.encodeToString(Kept.serializer(), k)); if (!tmp.renameTo(undoFile)) { undoFile.delete(); check(tmp.renameTo(undoFile)) } }
    @Synchronized fun put(uses: List<Use>) {
        file.parentFile?.mkdirs(); val tmp = File(file.parentFile, file.name + ".new")
        tmp.writeText(json.encodeToString(ListSerializer(Use.serializer()), uses)); if (!tmp.renameTo(file)) { file.delete(); check(tmp.renameTo(file)) }
    }
    @Synchronized fun add(more: List<Use>) { if (more.isNotEmpty()) put(all().filterNot { a -> more.any { it.id == a.id } } + more) }
    /** The links now stand on their notes; their old file is set aside. */
    @Synchronized fun retire() { if (file.exists()) file.renameTo(File(file.path + ".moved")) }
}
