package folio.compute

import folio.*
import folio.research.Evidence

/** Where a value on a page was taken from, and whether that still holds. The value itself is never changed here. */
class Origin(val source: Doc, val excerpt: Excerpt, /** Why it needs another look, or null. */ val doubt: String?)

/** An amount standing in a passage, as it will be written after the name. */
class Found(val at: IntRange, val text: String, val amount: Amount)

private val figure = Regex("""(?<![\p{L}\d.,])([$€£¥₹]\s?)?([1-9]\d{0,2}(?:[,\u00a0\u2009\u202f]\d{3})+(?:\.\d+)?|\d+(?:\.\d+)?)(?!\d|[.,]\d)""")
private val tens = Regex("""^\s?[×x]\s?10(?:\^\(?([−–-]?\d{1,2})\)?|(⁻?[⁰¹²³⁴⁵⁶⁷⁸⁹]{1,2}))(?!\d)""")
private val times = Regex("""^\s?(dozen|hundred|thousand|lakh|million|crore|billion|trillion)s?(?!\p{L})""", RegexOption.IGNORE_CASE)
private val moneyTimes = Regex("""^\s?(k|K|mn|m|M|bn|b|B|tn)(?!\p{L})""")
private val share = Regex("""^\s?(%|per\s?cent(?!\p{L}))""", RegexOption.IGNORE_CASE)
private const val RAISED = """([²³]|\^[23](?!\d)|[23](?![\d\p{L}]))?"""
private const val UNDER = """(?:⁻([¹²³])|\^?[−–-]([123])(?!\d))"""
private val firstWord = Regex("""^([\s-]?)(\p{L}[\p{L}\p{M}]*)""")
private val firstUnder = Regex("^$UNDER"); private val firstRaised = Regex("^$RAISED")
private val over = Regex("""^\s?/\s?(\p{L}[\p{L}\p{M}]*)$RAISED""")
private val dot = Regex("""^\s?[·⋅•]\s?(\p{L}[\p{L}\p{M}]*)(?:$UNDER|$RAISED)""")
private val beside = Regex("""^\s(\p{L}[\p{L}\p{M}]*)$UNDER""")
private val per = Regex("""^\s+per\s+(?:an?\s+|each\s+)?(\p{L}[\p{L}\p{M}]*)$RAISED""", RegexOption.IGNORE_CASE)
private val each = Regex("""^\s+(?:an?|each)\s+(second|minute|hour|day|week|month|year)(?!\p{L})""")
private val joins = Regex("""^\s?(?:±|\+/[−–-]|[–−-])\s?[$€£¥₹]?\s?\d|^\sto\s[−–-]?[$€£¥₹]?\s?\d""")
/** Another number comes, and the unit or the size may stand only there: “5, 10 and 20 mg”, “45.2 (12.3) years”. */
private val another = Regex("""^\s?(?:,|\(|\[|,?\s(?:and|or|then|vs\.?|versus))\s?[(−–-]?[$€£¥₹]?\s?\d""")
/** What the amount is for may still be said: “5 mg of it per day”. */
private val later = Regex("""^(?:\s+[\p{L}-]+){1,6}?\s+(?:per|every|daily|hourly|weekly|monthly|yearly|annually|an?\s+(?:second|minute|hour|day|week|month|year))(?!\p{L})""", RegexOption.IGNORE_CASE)
private val spreads = Regex("""\s?(?:±|\+/[−–-])\s?"""); private val ranges = Regex("""\s[–−-]\s|[–−-]|\sto\s"""); private val below = Regex("""\sto\s[−–-]""")
private val nextWord = Regex("""^\s+(\p{L}[\p{L}\p{M}]*)""")
private val stops = Regex("""^\s?[.,;:)\]}!?"'”’…—](?!\d)|^\s+[(\[“"'=&]|^\s*$""")
/** “Fig. 2”, “p. 14” and “Table 3” name a place. “USD 5” and “US$5” carry their money in front. */
private val named = Regex("""(?:(?<!\p{L})(?:fig|figs|figure|figures|table|tables|no|nos|p|pp|page|pages|eq|section|chapter|ch|vol|volume|ref|refs|appendix|version|step|phase|type|grade|level|day|week|month|year|group|sample|study|experiment)\.?|(?<!\p{L})(?-i:[A-Z]{3})|\p{L}[$€£¥₹]|[$€£¥₹])\s?$""", RegexOption.IGNORE_CASE)
/** The second half of something: “per 100 mL”, “45.2 (12.3)”. */
private val half = Regex("""(?<!\p{L})(?:per|every|each)\s$|\d%?\s?[(\[]$""", RegexOption.IGNORE_CASE)
/** Words that go on with the sentence and say nothing about the amount before them. */
private val little = ("of in on at to by and or for the was is are as vs if but so we it he she no not nor via due had has did may can be do its our all any who how than were have been that this with from when then " +
    "these those which while after before during because between into over under about also only both such more less most least they their there here some other will would could should must might cannot since until among across within without however where whose same").split(' ').toSet()
private val counted = setOf("people", "children", "men", "women", "mice", "sheep", "fish", "cattle")
/** Units that are also everyday words: “40 in 2024” is not forty inches. */
private val everyday = setOf("in", "a", "A", "at", "As")

private class Passage(val found: List<Found>, /** Numbers that stand here and could not be read with all that belongs to them. */ val unread: Set<Exact>)

/**
 * Every amount in a passage, with all of its unit, its sign and its size. Both sides of a number have to be understood:
 * what Folio cannot read in full it does not offer, and [against] does not judge by it.
 */
private fun scan(text: String): Passage {
    class Part(val at: IntRange, val bare: java.math.BigDecimal, val lead: String, val number: java.math.BigDecimal, val scaled: Boolean, val tails: List<String>?, val toNext: Boolean, val toPrev: Boolean, /** The spread after ±: it lends its unit and is no value itself. */ val spread: Boolean)
    val parts = ArrayList<Part>()
    for (m in figure.findAll(text)) {
        val money = m.groupValues[1].trim(); val bare = m.groupValues[2].filter { it.isDigit() || it == '.' }.toBigDecimal()
        val prev = parts.lastOrNull(); if (prev != null && m.range.first <= prev.at.last) continue // The 10 and the 3 of × 10⁻³.
        val before = text.substring(0, m.range.first); val last = before.lastOrNull()
        var ok = true; var minus = false; var toPrev = false; var start = m.range.first
        val gap = prev?.let { text.substring(it.at.last + 1, m.range.first) }.orEmpty(); val spread = spreads.matches(gap)
        // “10 kg –3 kg” is a range or a sign, and nobody can tell which.
        when {
            spread || ranges.matches(gap) -> toPrev = true
            below.matches(gap) -> { toPrev = true; minus = true; start-- }
            last != null && last in "−–-" -> {
                val h = before.dropLast(1).lastOrNull(); val held = before.dropLast(1).trimEnd()
                // After a number, “ −3” is a range or a sign, and nobody can tell which. COVID-19 is neither.
                if ((h == null || h.isWhitespace() || h in "([{“\"'=") && held.lastOrNull()?.let { it.isDigit() || it == '%' } != true && (prev == null || prev.at.last + 1 != held.length)) { minus = true; start-- } else ok = false
            }
            last != null -> {
                val p = before.trimEnd().lastOrNull()
                if (p != null && (p in "×*^±/·⋅<>≤≥~−–-" || last.isWhitespace() && p.isDigit()) || half.containsMatchIn(before) || named.containsMatchIn(before)) ok = false
            }
        }
        var i = m.range.last + 1; fun rest() = text.substring(i)
        var number = bare; var scaled = false
        fun size(by: java.math.BigDecimal) { number = number.multiply(by).stripTrailingZeros(); scaled = true }
        tens.find(rest())?.let { t ->
            val n = t.groupValues[1].takeIf { it.isNotEmpty() }?.replace('−', '-')?.replace('–', '-')?.toInt() ?: t.groupValues[2].let { r -> r.filter { it != '⁻' }.map { "⁰¹²³⁴⁵⁶⁷⁸⁹".indexOf(it) }.joinToString("").toInt() * if ('⁻' in r) -1 else 1 }
            size(java.math.BigDecimal.ONE.scaleByPowerOfTen(n)); i += t.value.length }
        (times.find(rest()) ?: if (money.isNotEmpty()) moneyTimes.find(rest()) else null)?.let { t ->
            if (t.groupValues[1].equals("dozen", true)) size(java.math.BigDecimal(12)) else size(java.math.BigDecimal.ONE.scaleByPowerOfTen(when (t.groupValues[1].let { if (it.length > 2) it.lowercase() else it }) { "hundred" -> 2; "lakh" -> 5; "crore" -> 7; "thousand", "k", "K" -> 3; "million", "m", "M", "mn" -> 6; "billion", "b", "B", "bn" -> 9; else -> 12 })); i += t.value.length }
        // After an amount comes an end, the other end of its range, or a word that goes on with the sentence.
        fun ends(unit: Boolean): Boolean { val r = rest(); if (joins.containsMatchIn(r)) return true
            if (later.containsMatchIn(r) || !unit && another.containsMatchIn(r)) return false
            if (stops.containsMatchIn(r)) return true
            val w = nextWord.find(r)?.groupValues?.get(1) ?: return false; return w.lowercase() in little || w.length > 3 && Units.of(w) == null && w.lowercase() !in setOf("every", "daily", "hourly", "weekly", "monthly", "yearly", "annually", "each", "twice", "thrice") }
        fun raised(g: String) = when (g.removePrefix("^")) { "2", "²" -> "²"; "3", "³" -> "³"; else -> "" }
        /** What the unit goes on with, or null when it goes on with something that cannot be read. */
        fun goesOn(): String? { val out = StringBuilder()
            while (true) { val r = rest()
                val o = over.find(r); if (o != null) { i += o.value.length; out.append(" per ").append(o.groupValues[1]).append(raised(o.groupValues[2])); continue }
                val d = dot.find(r); if (d != null) { if (Units.of(d.groupValues[1]) == null) return null; i += d.value.length; val u = d.groupValues[2] + d.groupValues[3]; if (u.isNotEmpty()) out.append(" per ").append(d.groupValues[1]).append(if (u in "¹1") "" else raised(u)) else { if (" per " in out) return null; out.append("·").append(d.groupValues[1]).append(raised(d.groupValues[4])) }; continue }
                val b = beside.find(r)?.takeIf { Units.of(it.groupValues[1]) != null }; if (b != null) { i += b.value.length; val u = b.groupValues[2] + b.groupValues[3]; out.append(" per ").append(b.groupValues[1]).append(if (u in "¹1") "" else raised(u)); continue }
                val p = per.find(r); if (p != null) { i += p.value.length; out.append(" per ").append(p.groupValues[1]).append(raised(p.groupValues[2])); continue }
                val e = each.find(r); if (e != null) { i += e.value.length; out.append(" per ").append(e.groupValues[1]); continue }
                return out.toString() } }
        val begin = i; var tails: List<String>? = null
        val s = share.find(rest()); val w = firstWord.find(rest()); val word = w?.groupValues?.get(2).orEmpty(); val tight = w != null && w.groupValues[1].isEmpty()
        when {
            !ok -> Unit
            s != null -> { i += s.value.length; if (money.isEmpty() && ends(true)) tails = listOf("%") }
            // “$5 and $10 million”: the size of the second may be the size of both.
            money.isNotEmpty() -> if (!tight) { val t = goesOn(); if (t != null && ends(true) && (scaled || t.isNotEmpty() || !another.containsMatchIn(rest()))) tails = listOf(t) }
            // 5m, 1990s and 2A: one letter held to a number has too many meanings.
            tight && word.length < 2 -> Unit
            w != null && Units.of(word) != null -> {
                i += w.value.length; val u = firstUnder.find(rest()); val t: String?
                if (u != null) { i += u.value.length; val n = u.groupValues[1] + u.groupValues[2]; t = goesOn()?.let { " per $word${if (n in "¹1") "" else raised(n)}$it" } }
                else { val r = firstRaised.find(rest())!!; i += r.value.length; t = goesOn()?.let { " $word${raised(r.groupValues[1])}$it" } }
                val whole = t?.takeIf { ends(true) }
                if (word in everyday && !tight && (whole == null || whole == " $word")) { val stop = i; i = begin; tails = listOfNotNull("".takeIf { ends(false) }, whole); if (whole != null && tails.size == 1) i = stop } else if (whole != null) tails = listOf(whole)
            }
            w == null -> if (ends(false)) tails = listOf("")
            w.groupValues[1] == " " && word.lowercase() in little -> if (ends(false)) tails = listOf("")
            w.groupValues[1] == " " && word.lowercase() !in setOf("a", "an", "per", "each", "every") && firstRaised.find(rest().drop(w.value.length))!!.value.isEmpty() && runCatching { Units.own(word) }.isSuccess -> {
                // What was counted, or a unit Folio does not know: 40 visitors, 200 kcal. The word stays with its number, and a plain count may also stand alone.
                i += w.value.length; val on = goesOn(); val name = word.length > 3 && word[0].isUpperCase() && word.drop(1).all { it.isLowerCase() }; val plural = word.length > 3 && word.all { it.isLowerCase() } && (word.endsWith("s") || word in counted)
                if (on != null && ends(true)) tails = if (on.isEmpty() && name) listOf("") else listOfNotNull(" $word$on", "".takeIf { on.isEmpty() && plural })
            }
        }
        val toNext = joins.containsMatchIn(rest()); parts += Part(start until i, bare, (if (minus) "−" else "") + money, number, scaled, tails, toNext, toPrev, spread)
    }
    val found = ArrayList<Found>(); val unread = HashSet<Exact>()
    parts.forEachIndexed { k, p ->
        val next = parts.getOrNull(k + 1)?.takeIf { p.toNext && it.toPrev }; val prev = parts.getOrNull(k - 1)?.takeIf { p.toPrev && it.toNext }
        fun plain(q: Part) = q.lead.none { it in Units.MONEY } && !q.scaled
        // In “10–12 kg” and “12.5 ± 0.3 kg” the unit belongs to both. What else the two do not share is not guessed.
        val tails = when {
            // What follows the dash of something that could not be read is no amount of its own: 1.2 × 10-3.
            p.tails == null || prev != null && prev.tails == null && !p.spread -> null
            p.toNext && next == null && p.tails == listOf("") -> null
            next != null && p.tails == listOf("") && next.tails == null -> null
            next != null && p.tails == listOf("") && plain(p) -> if (!plain(next)) null else next.tails!!.filter { it.isNotEmpty() }.ifEmpty { listOf("") }
            next != null && !p.scaled && next.scaled -> null
            prev != null && plain(p) && !plain(prev) && p.tails == listOf("") -> null
            prev != null && p.scaled && !prev.scaled && prev.lead.any { it in Units.MONEY } && p.lead.none { it in Units.MONEY } -> null
            else -> p.tails
        }
        val read = (if (p.spread) emptyList() else tails.orEmpty()).mapNotNull { t -> val written = p.lead + p.number.toPlainString() + t; runCatching { Formula.read("value = $written").given }.getOrNull()?.let { Found(p.at, written, it) } }
        if (read.isEmpty()) unread += Exact.of(p.bare) else found += read
    }
    return Passage(found.distinctBy { it.text }, unread)
}

/** The amounts in a passage a person can choose from, in order. Years and page numbers are among them. */
fun amountsIn(passage: String): List<Found> = scan(passage).found

/**
 * What speaks against a value that is said to come from this passage, or null. It says what Folio sees there, and where
 * Folio could not read every number it holds nothing against a number it does not see.
 */
fun against(given: Amount, passage: String): String? {
    val all = scan(passage); val same = all.found.filter { it.amount.number == given.number }
    return when {
        all.found.any { it.amount.same(given) } || all.unread.any { it == given.number || it == -given.number } -> null
        same.any { f -> listOf(f.amount, given).any { it.shown.isEmpty() && !it.percent } } -> null
        same.isNotEmpty() -> "The passage says ${same[0].text}."
        all.unread.isNotEmpty() || odd.containsMatchIn(passage) -> null
        else -> "Folio does not see ${given.write()} in this passage."
    }
}
/** Numbers written in a way Folio does not read at all: 0,125 and 12·5. */
private val odd = Regex("""\d[,·⋅]\d""")

/** What the line's ink is linked to. Null when it is linked to nothing, or to something this note may not show. */
fun origin(line: Line, docs: List<Doc>, evidence: Evidence, forPrivate: Boolean): Origin? {
    val passage = line.passage ?: return null
    val source = docs.firstOrNull { d -> !d.deleted && (forPrivate || !d.localOnly) && d.excerpts.any { it.id == passage } } ?: return null
    val e = source.excerpts.first { it.id == passage }
    val now = evidence[passage]?.let { evidence.current(it) }?.takeIf { it.id != passage }
    val given = line.formula?.given
    val doubt = when {
        now != null -> "You accepted a newer edition in place of this passage. It says: “${now.excerpt.quote.trim()}”"
        source.pdfHash != null && e.hash != source.pdfHash -> "The file of this paper changed after the passage was marked."
        given != null && e.quote.isNotBlank() -> against(given, e.quote)
        else -> null
    }
    return Origin(source, e, doubt)
}
/** The line points at a passage that is gone, or that this note may not show. */
fun lost(line: Line, docs: List<Doc>, forPrivate: Boolean) = line.passage != null && docs.none { d -> !d.deleted && (forPrivate || !d.localOnly) && d.excerpts.any { it.id == line.passage } }
