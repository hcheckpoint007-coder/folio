package folio.compute

import folio.*
import java.math.BigDecimal
import java.math.MathContext
import java.security.MessageDigest

// A line a person confirmed. The ink stays exactly as it was written; its words are its transcript, as with any
// transcribed ink, and this tag says only that the person confirmed those words for this ink. An older Folio keeps
// the tag and the transcript, and shows the ink.
private const val SUM = "folio-sum:"
internal fun sumTag(tag: String) = tag.startsWith(SUM)

enum class LineState {
    READY,
    /** The ink or its words are not what was confirmed. */
    CHANGED,
    /** Confirmed, and it can no longer be read one way, because of what else is on the page. */
    UNREAD
}

/** One confirmed line, on its page. [passage] is the passage its ink is linked to. */
class Line(val id: String, val page: Int, val strokes: Set<String>, val text: String, val day: String, val passage: String?, val state: LineState, val formula: Formula?, val why: String? = null) {
    val name get() = formula?.name.orEmpty()
    /** The name of the line, or its words when it has none. */
    val title get() = name.ifEmpty { text }
}

/** What a line comes to. */
sealed class Worked {
    /** [rests] are the lines it was worked out from, at any distance. */
    class Known(val amount: Amount, val rests: Set<String>) : Worked()
    class Open(val why: String, val needs: Set<String> = emptySet()) : Worked()
}

private fun Doc.inkOf(first: Stroke) = if (first.group == null) listOf(first) else strokes.filter { it.group == first.group }

/** What was confirmed: these strokes, drawn like this, saying this. Moving or resizing them changes nothing. */
private fun print(ink: List<Stroke>): String {
    val d = MessageDigest.getInstance("SHA-256")
    for (s in ink.sortedBy { it.id }) {
        d.update(s.id.encodeToByteArray()); d.update(s.transcript.trim().encodeToByteArray()); d.update(0)
        val b = java.nio.ByteBuffer.allocate(s.samples.size * 8 + s.outlines.sumOf { it.size } * 8)
        s.samples.forEach { b.putFloat(it.x).putFloat(it.y) }; s.outlines.forEach { o -> o.forEach { b.putFloat(it.x).putFloat(it.y) } }
        d.update(b.array())
    }
    return d.digest().take(8).joinToString("") { "%02x".format(it) }
}

/** The document with this ink confirmed as [text]. The strokes are kept together from now on, and nothing is redrawn. */
fun Doc.confirmLine(ids: Set<String>, text: String, day: String, group: String = uid()): Doc {
    val ink = strokes.filter { it.id in ids && it.tool != Tool.HIGHLIGHTER }.sortedBy { it.order }
    require(ink.isNotEmpty() && ink.map { it.page }.distinct().size == 1) { "Choose writing on one page." }
    val g = ink.map { it.group }.distinct().singleOrNull()?.takeIf { g -> strokes.count { it.group == g } == ink.size } ?: group.takeIf { ink.size > 1 }
    val first = ink.first().id; val mine = ink.mapTo(hashSetOf()) { it.id }
    val next = copy(strokes = strokes.map { if (it.id !in mine) it else it.copy(group = g, transcript = if (it.id == first) text.trim() else "") })
    // What was read as a unit stays one, even if the same letter is named on this page later.
    val units = runCatching { Formula.read(text).unitWords }.getOrDefault(emptySet()).filter { w -> w.none { it in ",:." } }.let { if (it.isEmpty()) "" else ":" + it.joinToString(".") }
    return next.copy(tags = tags.filterNot { t -> sumTag(t) && t.split(':').getOrNull(2) in mine } + "$SUM$day:$first:${print(next.strokes.filter { it.id in mine })}$units")
}

/** The ink stays, with its words. It is only no longer worked with. */
fun Doc.releaseLine(id: String): Doc = copy(tags = tags.filterNot { sumTag(it) && it.split(':').getOrNull(2) == id })

/** Every confirmed line of a document, and what they come to together. Reading changes nothing. */
class Working(doc: Doc) {
    val lines: List<Line>
    private val byKey: Map<String, List<Line>>
    val names: Set<String>

    init {
        val at = doc.strokes.associateBy { it.id }
        class Raw(val first: Stroke, val ink: List<Stroke>, val day: String, val same: Boolean, val units: Set<String>)
        val raw = doc.tags.filter(::sumTag).mapNotNull { t ->
            val p = t.split(':'); val first = at[p.getOrNull(2)] ?: return@mapNotNull null; val ink = doc.inkOf(first)
            Raw(first, ink, p[1], print(ink) == p.getOrNull(3), p.getOrNull(4)?.split('.').orEmpty().toSet())
            // Confirmed on two devices: the one that fits the ink as it is now.
        }.sortedByDescending { it.same }.distinctBy { it.first.id }
        names = raw.filter { it.same }.mapNotNull { r -> r.first.transcript.substringBefore('=', "").trim().takeIf { it.isNotEmpty() }?.let(::nameKey) }.toSet()
        lines = raw.map { r ->
            val text = r.first.transcript.trim(); val why = arrayOfNulls<String>(1)
            val f = if (!r.same) null else try { Formula.read(text, names, r.units) } catch (e: Refused) { why[0] = e.why; null }
            Line(r.first.id, r.first.page, r.ink.mapTo(linkedSetOf()) { it.id }, text, r.day, r.ink.firstNotNullOfOrNull { s -> s.link?.takeIf { it.startsWith("folio://excerpt/") }?.substringAfterLast('/') },
                if (!r.same) LineState.CHANGED else if (f == null) LineState.UNREAD else LineState.READY, f, why[0])
        }.sortedWith(compareBy({ it.page }, { l -> at.getValue(l.id).let { s -> (s.samples.minOfOrNull { it.y } ?: 0f) * s.scale + s.dy } }, { it.id }))
        byKey = lines.filter { it.formula != null && it.name.isNotEmpty() }.groupBy { it.formula!!.key }
    }

    operator fun get(id: String) = lines.firstOrNull { it.id == id }
    fun named(key: String) = byKey[key]?.singleOrNull()

    /**
     * What every line comes to. [trying] holds another number for a name, in the unit the page gives it, and is never
     * written anywhere. Each result is worked out a second way, and is not shown if the two differ.
     */
    fun work(trying: Map<String, Exact> = emptyMap()): Map<String, Worked> {
        val done = HashMap<String, Worked>(); val path = ArrayList<Line>()
        fun of(l: Line): Worked {
            done[l.id]?.let { return it }
            if (l in path) return Worked.Open("These lines need each other: ${(path.dropWhile { it != l } + l).joinToString(" → ") { it.title }}.")
            val f = l.formula ?: return Worked.Open(if (l.state == LineState.CHANGED) "The writing changed after you confirmed it." else l.why ?: "This line cannot be read.").also { done[l.id] = it }
            path += l
            val rests = linkedSetOf<String>(); val missing = linkedSetOf<String>(); var stop: String? = null; val have = HashMap<String, Amount>()
            for (n in f.term.names()) {
                val from = byKey[n].orEmpty()
                val one = when {
                    from.isEmpty() -> { missing += n; continue }
                    from.size > 1 && from.map { it.formula!!.term.plainly() }.distinct().size > 1 -> { stop = stop ?: "${from[0].name} is given ${from.size} times on these pages, and not the same way. Keep one."; continue }
                    else -> from[0]
                }
                when (val w = of(one)) {
                    is Worked.Known -> { have[n] = w.amount; rests += one.id; rests += w.rests }
                    is Worked.Open -> { if (w.needs.isNotEmpty()) missing += w.needs else stop = stop ?: if (w.why.startsWith("These lines")) w.why else "${one.title}: ${w.why}" }
                }
            }
            val w = when {
                stop != null -> Worked.Open(stop!!)
                missing.isNotEmpty() -> Worked.Open("Needs ${missing.joinToString(" and ") { k -> spelled(k) }}.", missing)
                else -> try {
                    val tried = trying[f.key].takeIf { f.name.isNotEmpty() && f.given != null }
                    val a = if (tried != null) f.given!!.with(tried) else value(f.term, have)
                    if (tried == null && !again(f.term, have, a)) Worked.Open("Folio worked this out in two ways and they differ, so it shows no result.") else Worked.Known(a, rests)
                } catch (e: Refused) { Worked.Open(e.why) }
            }
            path.removeAt(path.size - 1)
            // What was found out inside a circle depends on where it was entered, so it is found out again.
            if (path.isEmpty() || w is Worked.Known) done[l.id] = w
            return w
        }
        for (l in lines) of(l)
        return lines.associate { it.id to (done[it.id] ?: of(it)) }
    }

    /** A name as the person wrote it somewhere. */
    fun spelled(key: String): String { fun find(t: Term): String? = when (t) { is Term.Name -> t.name.takeIf { t.key == key }; is Term.Two -> find(t.a) ?: find(t.b); is Term.Minus -> find(t.of); is Term.Power -> find(t.of); is Term.Value -> null }
        return byKey[key]?.firstOrNull()?.name ?: lines.firstNotNullOfOrNull { it.formula?.term?.let(::find) } ?: key }

    /** The lines that change when this one does. */
    fun resting(id: String): List<Line> = work().filter { (_, w) -> w is Worked.Known && id in w.rests }.keys.mapNotNull(::get)

    /** The line with every name replaced by what it stands for: “12.50 USD × 40”. */
    fun filled(l: Line, worked: Map<String, Worked>): String? {
        val f = l.formula ?: return null; if (f.given != null) return null
        fun put(t: Term): Term = when (t) {
            is Term.Value -> t
            is Term.Name -> byKey[t.key]?.firstOrNull()?.let { (worked[it.id] as? Worked.Known)?.amount }?.let { Term.Value(it) } ?: t
            is Term.Minus -> Term.Minus(put(t.of)); is Term.Power -> Term.Power(put(t.of), t.n); is Term.Two -> Term.Two(t.sign, put(t.a), put(t.b))
        }
        return put(f.term).plainly()
    }

    companion object {
        private fun value(t: Term, have: Map<String, Amount>): Amount = when (t) {
            is Term.Value -> t.amount
            is Term.Name -> have.getValue(t.key)
            is Term.Minus -> -value(t.of, have)
            is Term.Power -> value(t.of, have).power(t.n)
            is Term.Two -> { val a = value(t.a, have); val b = value(t.b, have); when (t.sign) { '+' -> a + b; '−' -> a - b; '×' -> a * b; else -> a / b } }
        }

        /** A sum with no names in it, worked out twice. Null when the two ways differ. */
        fun alone(f: Formula): Amount? = value(f.term, emptyMap()).takeIf { again(f.term, emptyMap(), it) }

        private val fine = MathContext(60)
        /**
         * The same sum in decimals instead of fractions, and with metres, kilograms, dollars and the rest each made a
         * different size. A result whose unit is right grows by exactly what its unit says; a wrong one does not.
         */
        internal fun again(term: Term, have: Map<String, Amount>, found: Amount): Boolean {
            val all = (have.values.flatMap { it.dims.keys } + found.dims.keys + dims(term)).distinct().sorted()
            fun size(d: Map<String, Int>, sized: Boolean): BigDecimal = if (!sized) BigDecimal.ONE else d.entries.fold(BigDecimal.ONE) { s, (k, n) -> s.multiply(BigDecimal(PRIMES[all.indexOf(k) % PRIMES.size]).pow(n, fine), fine) }
            for (sized in listOf(false, true)) {
                var most = BigDecimal.ONE.movePointLeft(30)
                fun go(t: Term): BigDecimal {
                    fun leaf(a: Amount) = BigDecimal(a.value.over).divide(BigDecimal(a.value.under), fine).multiply(size(a.dims, sized), fine)
                    val v = when (t) {
                        is Term.Value -> leaf(t.amount); is Term.Name -> leaf(have.getValue(t.key)); is Term.Minus -> go(t.of).negate()
                        is Term.Power -> { val b = go(t.of); var r = BigDecimal.ONE; repeat(kotlin.math.abs(t.n)) { r = r.multiply(b, fine) }; if (t.n < 0) BigDecimal.ONE.divide(r, fine) else r }
                        is Term.Two -> { val a = go(t.a); val b = go(t.b); when (t.sign) { '+' -> a.add(b, fine); '−' -> a.subtract(b, fine); '×' -> a.multiply(b, fine); else -> a.divide(b, fine) } }
                    }
                    most = most.max(v.abs()); return v
                }
                val got = try { go(term) } catch (_: ArithmeticException) { return false }
                val want = BigDecimal(found.value.over).divide(BigDecimal(found.value.under), fine).multiply(size(found.dims, sized), fine)
                if (got.subtract(want).abs() > most.movePointLeft(40)) return false
            }
            return true
        }
        private fun dims(t: Term): Set<String> = when (t) { is Term.Value -> t.amount.dims.keys; is Term.Name -> emptySet(); is Term.Minus -> dims(t.of); is Term.Power -> dims(t.of); is Term.Two -> dims(t.a) + dims(t.b) }
        private val PRIMES = intArrayOf(3, 7, 11, 13, 17, 19, 23, 29, 31, 37, 41, 43)
    }
}
