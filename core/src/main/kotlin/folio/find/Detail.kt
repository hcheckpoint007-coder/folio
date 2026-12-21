package folio.find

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
        val g = whole.reversed().chunked(3).joinToString(",").reversed(); return if (frac.isEmpty()) g else "$g.$frac" }
    private val amount = Regex("(₹|\\$|€|£|\\b(?:rs\\.?|inr|usd|eur|gbp)\\s?)?\\s?(\\d{1,3}(?:,\\d{2,3})+|\\d+(?:\\.\\d+)?)\\s?(k\\b)?\\s?(rupees|usd|eur|gbp|inr)?", RegexOption.IGNORE_CASE)
    private val date = Regex("\\b(\\d{4}-\\d{2}-\\d{2}|\\d{1,2}\\s+(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\s*\\d{0,4}|(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\s+\\d{1,2}(?:,\\s*\\d{4})?)\\b", RegexOption.IGNORE_CASE)
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val common = setOf("where", "did", "write", "wrote", "the", "what", "was", "were", "before", "after", "changed", "change", "it", "my", "in", "of", "a", "an", "i", "is", "for", "when", "which", "how", "much", "per", "and")

    /** Amounts in a piece of text, with their currency where it is written. A bare number without a currency is not a price. */
    fun amounts(text: String): List<Amount> = amount.findAll(text).mapNotNull { m ->
        val cur = (m.groupValues[1].trim().lowercase().trimEnd('.').ifEmpty { m.groupValues[4].lowercase() }).let { currencies[it] }
        if (cur == null && m.groupValues[3].isEmpty()) return@mapNotNull null
        val n = m.groupValues[2].replace(",", "").toBigDecimalOrNull() ?: return@mapNotNull null
        Amount(if (m.groupValues[3].isNotEmpty()) n * BigDecimal(1000) else n, cur)
    }.toList()

    fun dayOf(s: String): Pair<Int, Int>? { val m = date.find(s) ?: return null; val t = m.value.lowercase()
        Regex("(\\d{4})-(\\d{2})-(\\d{2})").find(t)?.let { return it.groupValues[2].toInt() to it.groupValues[3].toInt() }
        val mon = months.indexOfFirst { it in t }.takeIf { it >= 0 } ?: return null; val d = Regex("\\d{1,2}").find(t)?.value?.toInt() ?: return null; return (mon + 1) to d }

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
        val values = priced.flatMap { it.amounts }.distinctBy { it.value to it.currency }
        val ordered = priced.takeIf { h -> h.size > 1 && h.all { dayOf(it.written ?: "") != null } }
            ?.sortedWith(compareBy({ dayOf(it.written!!)!!.first }, { dayOf(it.written!!)!!.second }))
        return Found(query, terms, interpretations, hits, values.size > 1, ordered)
    }
}
