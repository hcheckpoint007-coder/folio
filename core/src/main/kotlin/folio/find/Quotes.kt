package folio.find

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Whether quoted prices can be compared, and what changed if they can. A common word finds candidates but never makes two quotes the same thing:
 * a quote needs the same named place, the same currency and the same basis (per night, per stay with its nights, a deposit is never a rate), and an
 * order the notes themselves date. Otherwise the person is offered the choice and no difference is computed. Nothing is converted between currencies,
 * and taxes are counted only where written.
 */
object Quotes {
    enum class Basis(val says: String) { NIGHT("per night"), STAY("per stay"), DEPOSIT("deposit"), UNKNOWN("basis not stated") }
    /** The same rate: exactly, or, where one was worked out from a whole stay, to the figures the other was written with (₹10,000 for 3 nights is ₹3,333 a night). */
    private fun same(a: Quote, b: Quote): Boolean { val x = a.nightly!!.value; val y = b.nightly!!.value; if (x.compareTo(y) == 0) return true; if (a.basis == b.basis) return false
        val figures = maxOf(0, (if (a.basis == Basis.STAY) y else x).scale()); return x.setScale(figures, RoundingMode.HALF_UP).compareTo(y.setScale(figures, RoundingMode.HALF_UP)) == 0 }
    data class Quote(val hit: Hit, val amount: Amount, val place: String?, val basis: Basis, val nights: Int?, val day: Detail.Day?) {
        /** The nightly rate, where the quote gives one or a stay with its nights. */
        val nightly: Amount? get() = when (basis) { Basis.NIGHT -> amount
            Basis.STAY -> nights?.takeIf { it > 0 }?.let { Amount(amount.value.divide(BigDecimal(it), 2, RoundingMode.HALF_UP).stripTrailingZeros(), amount.currency) }
            else -> null }
    }
    sealed interface Verdict { val set: List<Quote> }
    data class Change(val from: Quote, val to: Quote, val perNight: Amount, val nights: Int?, val total: Amount?, override val set: List<Quote>) : Verdict
    data class Choose(val why: String, val options: List<Quote>, override val set: List<Quote>) : Verdict
    data class Apart(val why: String, override val set: List<Quote>) : Verdict

    private val place = Regex("\\b([A-Z][\\p{L}'’]+(?:\\s+[A-Z][\\p{L}'’]+)*)\\s+(?i:hotel|inn|resort|lodge|guest ?house|hostel)\\b|\\b(?i:hotel|inn|resort|lodge)\\s+([A-Z][\\p{L}'’]+(?:\\s+[A-Z][\\p{L}'’]+)*)")
    private val nightsIn = Regex("\\b(\\d+|one|two|three|four|five|six|seven)\\s+nights?\\b", RegexOption.IGNORE_CASE)
    private val small = listOf("zero", "one", "two", "three", "four", "five", "six", "seven")
    private fun count(s: String) = nightsIn.find(s)?.groupValues?.get(1)?.let { it.toIntOrNull() ?: small.indexOf(it.lowercase()).takeIf { n -> n > 0 } }

    private val bases = listOf(Basis.DEPOSIT to Regex("\\b(deposit|advance|booking fee|token amount)\\b"), Basis.NIGHT to Regex("per night|a night|/\\s?night|nightly|each night"),
        Basis.STAY to Regex("per stay|for the stay|in total|total for|for \\w+ nights"))
    /** A price for a night that is payable in advance is no deposit. */
    private val DEPOSIT = Regex("\\b(deposit|(?<!in )advance|booking fee|token amount)\\b")
    private val clause = Regex("[,;()]|\\b(?:and|or|plus)\\b", RegexOption.IGNORE_CASE)

    fun of(hits: List<Hit>): List<Quote> = hits.flatMap { h -> val s = h.sentence; val placed = Detail.placed(s)
        val name = place.find(s)?.let { (it.groupValues[1].ifBlank { it.groupValues[2] }).trim() }?.takeIf { it.lowercase() !in setOf("the", "a", "this", "that") }
        placed.mapIndexed { i, (at, a) ->
            // A sentence with one amount speaks of that amount. With several, each has only the words of its own clause: those after it, else those before it.
            val (basis, said) = if (placed.size == 1) bases.filter { it.second.containsMatchIn(s.lowercase()) }.let { l -> (l.firstOrNull { it.first != Basis.DEPOSIT || l.size == 1 || DEPOSIT.containsMatchIn(s.lowercase()) }?.first ?: Basis.UNKNOWN) } to s
                else { val after = s.substring(at.last + 1, placed.getOrNull(i + 1)?.first?.first ?: s.length).split(clause).first().lowercase()
                    val before = s.substring(placed.getOrNull(i - 1)?.first?.let { it.last + 1 } ?: 0, at.first).split(clause).last().lowercase()
                    bases.filter { it.second.containsMatchIn(after) }.minByOrNull { it.second.find(after)!!.range.first }?.let { it.first to after }
                        ?: bases.filter { it.second.containsMatchIn(before) }.maxByOrNull { it.second.findAll(before).last().range.first }?.let { it.first to before } ?: (Basis.UNKNOWN to "") }
            Quote(h, a, name, basis, if (basis == Basis.STAY) count(said) else count(s), (h.written ?: "").let(Detail::dayOf)) }
    }

    /** [nights] is the stay being planned, where the notes state it. */
    fun compare(hits: List<Hit>, nights: Int? = null): Verdict? {
        val all = of(hits); if (all.size < 2) return null
        val main = all.groupingBy { it.amount.currency }.eachCount().maxByOrNull { it.value }?.key
        val rates = all.filter { it.amount.currency == main && it.nightly != null }
        val set = all
        if (rates.size < 2) return Apart(buildString {
            append(if (all.any { it.amount.currency == main && it.nightly == null && it.basis != Basis.DEPOSIT }) "Not every amount here says what it is for, so they are not compared" else "These amounts are not the same kind of price")
            all.filter { it.amount.currency != main }.takeIf { it.isNotEmpty() }?.let { append("; ${it.size} in another currency, not converted") }
            all.filter { it.basis == Basis.DEPOSIT }.takeIf { it.isNotEmpty() }?.let { append("; a deposit is not a rate") }
            append(".") }, set)
        val places = rates.map { it.place?.lowercase() }.toSet()
        if (places.size > 1 || null in places) return Choose(
            if (null in places) "Not every quote names the place it is for. Choose the ones that are the same place." else "These quotes are for different places: ${rates.mapNotNull { it.place }.distinct().joinToString(" and ")}. Choose one.", rates, set)
        if (rates.any { it.day == null }) return Choose("Not every quote says when it was given, so which came first is not known. Choose the earlier one.", rates, set)
        val days = rates.map { it.day }; if (days.distinct().size == 1) return Choose("The notes give these quotes the same date, so which came first is not known. Choose the earlier one.", rates, set)
        if (!Detail.inOrder(days)) return Choose("The dates of these quotes do not all say their year, so which came first is not known. Choose the earlier one.", rates, set)
        val ordered = rates.sortedWith(compareBy(Detail.earlier) { it.day!! })
        val from = ordered.first(); val to = ordered.last()
        // Two rates on the first day, or on the last, leave open which of them changed.
        if (listOf(from, to).any { e -> rates.any { it.day == e.day && !same(it, e) } }) return Choose("The notes give more than one rate on the same day. Choose the ones to compare.", rates, set)
        val per = Amount(to.nightly!!.value - from.nightly!!.value, main)
        val n = nights ?: to.nights ?: from.nights
        return Change(from, to, per, n, n?.let { Amount(per.value * BigDecimal(it), main) }, set)
    }
}
