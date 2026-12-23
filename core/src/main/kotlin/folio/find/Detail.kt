package folio.find

import folio.compute.Figures
import java.math.BigDecimal

/**
 * Find the detail I remember: exact passages first, with no model. Amounts are read in the forms people write them (₹4,000, Rs 4000, INR 4,000, 4k) and
 * compared as numbers; an interpretation such as "4k → ₹4,000" is offered only where the currency is known from the notes and is always shown, never applied
 * silently. Which came first is decided only by a date written in the passage, never by when a file was saved. Where passages disagree, that is said first.
 */
data class Amount(val value: BigDecimal, val currency: String?) {
    override fun toString() = (currency?.let { Detail.symbol(it) } ?: "") + Detail.grouped(value)
}

/** One passage that can be opened: which note, which page, and its words. */
data class Passage(val doc: String, val title: String, val text: String, val page: Int? = null)

data class Hit(val passage: Passage, val sentence: String, val matched: List<String>, val amounts: List<Amount>, /** A date written in the sentence or its passage. */ val written: String?)

data class Found(
    val query: String, val terms: List<String>, /** Shown to the person, never applied silently. */ val interpretations: List<String>,
    val hits: List<Hit>, /** Different amounts for the same thing. */ val disagree: Boolean,
    /** In the order the notes themselves date them, or null where they do not say. */ val ordered: List<Hit>?,
)

object Detail {
    private val currencies = mapOf("₹" to "INR", "rs" to "INR", "inr" to "INR", "rupees" to "INR", "$" to "USD", "usd" to "USD", "€" to "EUR", "eur" to "EUR", "£" to "GBP", "gbp" to "GBP")
    fun symbol(code: String) = when (code) { "INR" -> "₹"; "USD" -> "$"; "EUR" -> "€"; "GBP" -> "£"; else -> "$code " }
    fun grouped(v: BigDecimal): String { val s = v.stripTrailingZeros().toPlainString(); val whole = s.substringBefore('.'); val frac = s.substringAfter('.', "")
        val g = whole.reversed().chunked(3).joinToString(",").reversed().replace("-,", "-"); return if (frac.isEmpty()) g else "$g.${frac.padEnd(2, '0')}" }
    private val amount = Regex("(₹|\\$|€|£|\\b(?:rs\\.?|inr|usd|eur|gbp)\\s?)?\\s?(${Figures.TOKEN})(?:\\s?(k|thousand|lakhs?|lacs?|crores?|cr|millions?|mn|billions?|bn)\\b)?\\s?(rupees|usd|eur|gbp|inr)?", RegexOption.IGNORE_CASE)
    private val scales = mapOf("k" to 1_000L, "thousand" to 1_000L, "lakh" to 100_000L, "lac" to 100_000L, "crore" to 10_000_000L, "cr" to 10_000_000L, "million" to 1_000_000L, "mn" to 1_000_000L, "billion" to 1_000_000_000L, "bn" to 1_000_000_000L)
    /** What makes the number before it more than it reads: a letter that is no known scale (“$5m”), or thousands after a space (“€1 200”). */
    private val more = Regex("^(?:\\p{L}(?!\\p{L})|[ \\u00a0\\u202f]\\d{3}(?!\\d))")
    private const val MONTH = "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|(?-i:May|MAY)|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\\b"
    private const val YEAR = "((?:19|20)\\d{2}|['’]\\d{2})\\b"
    /** A day as written, with its month named in full or by its short name: “2 separate rooms” and “5 marks” are none, nor is the verb in “2 may come”. */
    private val date = Regex("\\b(?:(\\d{4})-(\\d{2})-(\\d{2})\\b|(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?$MONTH(?:\\.?,?\\s+$YEAR)?|$MONTH\\.?\\s+(\\d{1,2})(?:st|nd|rd|th)?\\b(?:,?\\s+$YEAR)?)", RegexOption.IGNORE_CASE)
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val common = setOf("where", "did", "write", "wrote", "the", "what", "was", "were", "before", "after", "changed", "change", "it", "my", "in", "of", "a", "an", "i", "is", "for", "when", "which", "how", "much", "per", "and")

    /** Amounts in a piece of text, with their currency where it is written. A number without a currency is not a price, and one that reads two ways is left out. */
    fun amounts(text: String): List<Amount> = placed(text).map { it.second }
    /** The same, each with where it stands in the text. */
    fun placed(text: String): List<Pair<IntRange, Amount>> = amount.findAll(text).mapNotNull { m ->
        val cur = (m.groupValues[1].trim().lowercase().trimEnd('.').ifEmpty { m.groupValues[4].lowercase() }).let { currencies[it] } ?: return@mapNotNull null
        val n = Figures.read(m.groupValues[2], price = true) ?: return@mapNotNull null; val scale = scales[m.groupValues[3].lowercase().removeSuffix("s")]
        if (scale == null && m.groupValues[4].isEmpty() && more.containsMatchIn(text.substring(m.groups[2]!!.range.last + 1))) return@mapNotNull null
        m.range to Amount(if (scale != null) n * BigDecimal(scale) else n, cur)
    }.toList()

    /** A day written in a note, with its year where the note gives one. */
    data class Day(val year: Int?, val month: Int, val day: Int)
    fun dayOf(s: String): Day? { val g = date.find(s)?.groupValues ?: return null
        val month = if (g[2].isNotEmpty()) g[2].toInt() else months.indexOf(g[5].ifEmpty { g[7] }.take(3).lowercase()) + 1; val day = (g[3] + g[4] + g[8]).toInt()
        val year = (g[1] + g[6] + g[9]).let { if (it.isEmpty()) null else if (it[0].isDigit()) it.toInt() else 2000 + it.drop(1).toInt() }
        return if (month in 1..12 && day in 1..31) Day(year, month, day) else null }
    /**
     * Whether the notes say which of these days came first: every one has its year, or none has and they lie within half a year. “28 December” and
     * “3 January” with no year, or a year on only one of two, leave it open.
     */
    fun inOrder(days: List<Day?>): Boolean { val d = days.filterNotNull(); if (d.size < days.size || d.distinct().size < 2) return false
        return d.all { it.year != null } || d.all { it.year == null } && d.maxOf { it.month } - d.minOf { it.month } <= 6 }
    val earlier: Comparator<Day> = compareBy({ it.year ?: 0 }, { it.month }, { it.day })

    fun search(query: String, passages: List<Passage>): Found {
        val q = query.lowercase()
        val terms = q.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 && it !in common }.distinct()
        // "4k" becomes a visible ₹4,000 only where the notes themselves name the currency; "4K camera" stays as written.
        val known = passages.flatMap { amounts(it.text) }.mapNotNull { it.currency }.toSet().singleOrNull()
        val interpretations = Regex("\\b(\\d+(?:\\.\\d+)?)k\\b").findAll(q).mapNotNull { m ->
            if (Regex("\\b${Regex.escape(m.value)}\\s+(camera|monitor|tv|display|video|resolution)").containsMatchIn(q) || known == null) null
            else "${m.value} → ${Amount(BigDecimal(m.groupValues[1]) * BigDecimal(1000), known)}" }.toList()
        val hits = passages.flatMap { p -> p.text.split(Regex("(?<=[.!?])\\s+|\\n")).map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { s ->
            val low = s.lowercase(); val matched = terms.filter { t -> t in low || (t.endsWith("s") && t.dropLast(1) in low) }
            if (matched.isEmpty()) null else Hit(p, s, matched, amounts(s), date.find(s)?.value ?: date.find(p.text)?.value)
        } }.sortedWith(compareByDescending<Hit> { it.matched.size }.thenByDescending { it.amounts.size })
        // Every matching passage that names an amount is compared: a passage that says "hotel" but not "price" can hold the original quote.
        val priced = hits.filter { it.amounts.isNotEmpty() }
        val values = priced.flatMap { it.amounts }.distinctBy { it.value.stripTrailingZeros() to it.currency }
        val ordered = priced.takeIf { h -> inOrder(h.map { dayOf(it.written ?: "") }) }?.sortedWith(compareBy(earlier) { dayOf(it.written!!)!! })
        return Found(query, terms, interpretations, hits, values.size > 1, ordered)
    }
}
