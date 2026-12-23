package folio.research

import folio.Excerpt
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Numbers a source reports, read without any model and confirmed by the person before anything uses them.
 * All arithmetic is exact; only a relative change is rounded, and it says so.
 */
data class Reading(val label: String, val value: BigDecimal, val unit: String) {
    val title get() = "${plain(value)}$unit"
}

/** A length of time as it was written, with enough to compare it to another one. */
data class Window(val words: String, private val amount: BigDecimal, private val unit: Span, val beyond: Boolean = false) {
    enum class Span(val names: String, val minutes: Long, val months: Int) {
        MINUTE("minute", 1, 0), HOUR("hour", 60, 0), DAY("day", 1440, 0), WEEK("week", 10080, 0), MONTH("month", 0, 1), YEAR("year", 0, 12)
    }
    private val clock = amount.multiply(BigDecimal(if (unit.minutes > 0) unit.minutes else unit.months.toLong()))
    private val calendar = unit.months > 0

    /** Negative, zero or positive; null when days and months cannot be compared exactly. */
    fun compare(other: Window): Int? = if (calendar != other.calendar) null else clock.compareTo(other.clock)
    private val days = clock.toDouble() * (if (calendar) 30.44 else 1.0 / 1440)
    /** Which is longer, roughly where it cannot be exact: a month is longer than two weeks. For putting results in order, never for calling two times the same. */
    fun order(other: Window): Int = compare(other) ?: days.compareTo(other.days)
    fun same(other: Window?) = other != null && compare(other) == 0

    companion object {
        private val numbers = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")
        private val pattern = Regex(
            """(?<![\p{L}\d.])((?:at least|more than|longer than|over|beyond)\s+)?(\d+(?:\.\d+)?|an?|${numbers.drop(1).joinToString("|")})[\s\u00a0-]+(minute|hour|day|week|month|year)s?(?!\p{L})""",
            RegexOption.IGNORE_CASE
        )

        private val point = Regex("""(?<![\p{L}\d])(minute|hour|day|week|month|year)\s+(\d{1,3})(?![\d.]*\d|\p{L})|(?<!\p{L})(baseline)(?!\p{L})|(?<![\p{L}\d.])(\d{1,3})\s?(min|h|hrs?|wks?|mo|yrs?)(?!\p{L})""", RegexOption.IGNORE_CASE)
        private val short = mapOf("m" to Span.MINUTE, "h" to Span.HOUR, "w" to Span.WEEK, "y" to Span.YEAR)

        /** Every length of time written in a text, in order, with where it stands. [points] adds “week 4” and “baseline”, which name a moment in a study. */
        fun all(text: String, points: Boolean = false): List<Pair<IntRange, Window>> {
            val lengths = pattern.findAll(text).map { m ->
                val written = m.groupValues[2].lowercase()
                val amount = written.toBigDecimalOrNull() ?: if (written.startsWith("a")) BigDecimal.ONE else BigDecimal(numbers.indexOf(written))
                val beyond = m.groupValues[1].isNotBlank()
                m.range to Window(m.value.drop(m.groupValues[1].length).replace(Regex("\\s+"), " "), amount,
                    Span.entries.first { it.names == m.groupValues[3].lowercase() }, beyond)
            }.toList()
            if (!points) return lengths
            val moments = point.findAll(text).map { m ->
                m.range to if (m.groupValues[3].isNotEmpty()) Window(m.value, BigDecimal.ZERO, Span.DAY)
                    else if (m.groupValues[4].isNotEmpty()) Window(m.value, BigDecimal(m.groupValues[4]), if (m.groupValues[5].equals("mo", true)) Span.MONTH else short.getValue(m.groupValues[5].take(1).lowercase()))
                    else Window(m.value.replace(Regex("\\s+"), " "), BigDecimal(m.groupValues[2]), Span.entries.first { it.names == m.groupValues[1].lowercase() })
            }
            // In “Day 1 Day 7” the first reading from the left is the right one: never “1 Day”.
            val out = mutableListOf<Pair<IntRange, Window>>()
            for (next in (lengths + moments).sortedBy { it.first.first }) if (out.isEmpty() || next.first.first > out.last().first.last) out += next
            return out
        }

        fun of(text: String) = all(text).firstOrNull()?.second

        /** A time as a paper or a person gives it for a measurement: a length, “week 4” or “baseline”. */
        fun measured(text: String) = all(text, points = true).firstOrNull()?.second
    }
}

/** What one passage reports: two values measured the same way, when, and in whom. */
data class Finding(
    val first: Reading, val second: Reading, val window: Window? = null, val sample: String = "",
    /** A passage that reports the same study, confirmed by the person. */
    val repeats: String? = null,
    /** The passage of an earlier edition whose values these replace, by the person's decision. */
    val replaces: String? = null
) {
    val gap: Outcome get() = gap(first, second)
    /** The same comparison told the other way round. */
    fun turned() = copy(first = second, second = first)
    /** With the group that is ahead first, so a relative change is the gain over the other one. */
    fun ahead() = if ((gap as? Outcome.Value)?.amount?.signum() == -1) turned() else this
    val named get() = first.label.isNotBlank() && second.label.isNotBlank()
    val topic get() = "${first.label.trim()} and ${second.label.trim()}"
    /** Which two things are compared, whatever order or capitals a source uses. */
    val key get() = setOf(plainer(first.label), plainer(second.label))
}

sealed class Outcome {
    data class Value(val amount: BigDecimal, val unit: String) : Outcome() {
        /** How far apart, whichever is ahead. */
        val size get() = Value(amount.abs(), unit)
        val title: String get() = when (unit) {
            "%" -> "${plain(amount)} percentage ${if (amount.abs().compareTo(BigDecimal.ONE) == 0) "point" else "points"}"
            "" -> plain(amount)
            else -> "${plain(amount)} ${unit.trim()}"
        }
        val short: String get() = if (unit == "%") title.replace("percentage ", "") else title
    }
    /** No number, and why. Never a zero or a guess. */
    data class Missing(val why: String) : Outcome()

    val text: String get() = when (this) { is Value -> title; is Missing -> why }
}

fun plain(value: BigDecimal): String = value.stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }.toPlainString()

fun gap(a: Reading, b: Reading): Outcome =
    if (a.unit != b.unit) Outcome.Missing("The units differ: ${a.unit.ifBlank { "none" }} and ${b.unit.ifBlank { "none" }}")
    else Outcome.Value(a.value - b.value, a.unit)

/** The change relative to the second value, in percent, rounded to two decimals. */
fun relative(a: Reading, b: Reading): Outcome = when {
    a.unit != b.unit -> Outcome.Missing("The units differ")
    b.value.signum() == 0 -> Outcome.Missing("Nothing can be relative to zero")
    else -> Outcome.Value((a.value - b.value).multiply(BigDecimal(100)).divide(b.value.abs(), 2, RoundingMode.HALF_UP), "% relative")
}

/** A personal rule in the writer's own words, such as “follow up if the gap is at least 10 points”. */
data class Rule(val text: String, val test: Test, val threshold: BigDecimal, val relative: Boolean) {
    enum class Test(val title: String) { AT_LEAST("at least"), MORE_THAN("more than"), AT_MOST("at most"), LESS_THAN("less than") }

    /** True, false, or null when there is nothing to check or the units do not fit. */
    fun holds(f: Finding?, gap: Outcome? = f?.gap): Boolean? {
        if (f == null || gap !is Outcome.Value) return null
        val value = if (relative) (relative(f.first, f.second) as? Outcome.Value)?.amount ?: return null else gap.amount
        val c = value.compareTo(threshold)
        return when (test) { Test.AT_LEAST -> c >= 0; Test.MORE_THAN -> c > 0; Test.AT_MOST -> c <= 0; Test.LESS_THAN -> c < 0 }
    }

    /** The first value at which the rule changes its answer while the second stays as it is. */
    fun boundary(f: Finding): BigDecimal? = if (relative || f.first.unit != f.second.unit) null else f.second.value + threshold

    companion object {
        private val pattern = Regex(
            """(at least|no less than|≥|>=|more than|over|above|greater than|>|at most|no more than|≤|<=|less than|under|below|<)\s*(\d+(?:\.\d+)?)\s*(percentage points?|points?|pts?|pp|%|percent)?""",
            RegexOption.IGNORE_CASE
        )
        private val subject = Regex("""\b(gap|difference|advantage|lead|change|effect|benefit)\b|\bpoints?\b|\bpp\b""", RegexOption.IGNORE_CASE)

        fun of(text: String): Rule? {
            if (!subject.containsMatchIn(text)) return null
            val m = pattern.findAll(text).singleOrNull() ?: return null
            val test = when (m.groupValues[1].lowercase()) {
                "at least", "no less than", "≥", ">=" -> Test.AT_LEAST
                "at most", "no more than", "≤", "<=" -> Test.AT_MOST
                "less than", "under", "below", "<" -> Test.LESS_THAN
                else -> Test.MORE_THAN
            }
            return Rule(text.trim(), test, BigDecimal(m.groupValues[2]), m.groupValues[3].lowercase() in setOf("%", "percent"))
        }
    }
}

// How a confirmed finding is kept. One readable line in the passage's observation: it syncs, merges and is undone
// like any other words, and a release that does not know it shows it as it is written.
private const val VALUES = "Values · "
private val measured = Regex("""(.+) = (-?\d+(?:\.\d+)?)(.*)""")

/** For telling two labels apart: capitals, width and spacing do not matter, letters and vowel signs do. */
internal fun plainer(value: String) = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
    .lowercase(java.util.Locale.ROOT).replace(Regex("\\s+"), " ").trim()

private fun clean(label: String) = label.replace('·', '-').replace('=', '-').replace(Regex("\\s+"), " ").trim()

fun Finding.line(): String = VALUES + listOfNotNull(
    "${clean(first.label)} = ${plain(first.value)}${first.unit}", "${clean(second.label)} = ${plain(second.value)}${second.unit}",
    window?.let { "measured at ${it.words}" }, sample.ifBlank { null }?.let { "in ${clean(it)}" },
    repeats?.let { "repeats $it" }, replaces?.let { "replaces $it" }
).joinToString(" · ")

/** The values the person confirmed for this passage, or null. A line that no longer reads as values is not guessed at. */
fun Excerpt.finding(): Finding? {
    val parts = comment.lineSequence().firstOrNull { it.startsWith(VALUES) }?.removePrefix(VALUES)?.split(" · ") ?: return null
    fun reading(part: String?) = part?.let(measured::matchEntire)?.destructured?.let { (label, value, unit) -> Reading(label.trim(), BigDecimal(value), unit.trim()) }
    fun tail(name: String) = parts.drop(2).firstOrNull { it.startsWith("$name ") }?.removePrefix("$name ")?.trim()
    return Finding(reading(parts.getOrNull(0)) ?: return null, reading(parts.getOrNull(1)) ?: return null,
        tail("measured at")?.let(Window::measured), tail("in").orEmpty(), tail("repeats"), tail("replaces"))
}

/** The person's own observation, without the lines Folio keeps. */
fun Excerpt.observation(): String = comment.lines().filterNot { it.startsWith(VALUES) || ownLine(it) }.joinToString("\n").trim()

fun Excerpt.with(finding: Finding?, observation: String = observation()): Excerpt = copy(comment = (listOf(observation.trim()) +
    listOfNotNull(finding?.line()) + comment.lines().filter(::ownLine)).filter { it.isNotBlank() }.joinToString("\n"))

/** A pair of values found in a text, offered for checking. Nothing is stored until the person confirms it. */
data class Proposal(val finding: Finding, val quote: String, val limits: String = "")

private val amount = Regex("""(?<![\p{L}\d.,])(\d+(?:\.\d+)?)\s?(%|percent\b|per cent\b)(?!\s*(?:CI\b|C\.I\.|confidence|credible))""", RegexOption.IGNORE_CASE)
private val people = Regex("""(?<![\d.])(\d[\d,]*)\s+((?:\p{L}+\s+)?(?:participants|students|pupils|people|adults|children|patients|respondents|volunteers|subjects|learners|women|men|readers|workers|households|nurses|teachers|infants|mothers|drivers|farmers|employees))\b|\bn\s?=\s?(\d+)(?:\s+(\p{L}{3,}s)\b)?""", RegexOption.IGNORE_CASE)
private val limit = Regex("""\b(?:did not|was not|were not|cannot|not tested|not measured|no follow-up)\b""", RegexOption.IGNORE_CASE)

// How a sentence names the two groups it compares. Read by the shape of the sentence; a name that is not clear is left
// blank for the person, because a wrong name is harder to notice than a missing one.
private val joins = setOf("and", "or", "versus", "vs", "vs.", "against", "compared", "than", "while", "whereas", "but", "who", "that", "which", "when", "where", "at", "after", "before",
    "by", "within", "during", "over", "to", "from", "as", "because", "although", "then", "per", "respectively", "overall", "only", "about", "roughly", "nearly", "almost")
private val verbs = setOf("was", "were", "is", "are", "be", "been", "had", "has", "have", "did", "does", "got", "gave", "held", "kept", "met", "made", "fell", "rose", "grew", "ran", "went", "saw", "felt",
    "left", "took", "won", "lost", "stood", "said", "could", "would", "can", "may", "still", "also", "became", "began", "chose", "found", "slept", "spent", "thought", "wrote", "read", "sat", "set")
private const val GROUP = "with|in|for|using|under|among|given|receiving|taking|doing|assigned to|allocated to"
private val ofGroup = Regex("""^of\s+(?:the\s+|all\s+|these\s+)?(.*)$""", RegexOption.IGNORE_CASE)
private val inner = Regex("""^((?:[\p{L}\p{M}'-]+\s+){0,4}?)(?:$GROUP)\s+(?:the\s+)?(.*)$""", RegexOption.IGNORE_CASE)
private val direct = Regex("""^(?:$GROUP|after)\s+(?:the\s+)?(.*)$""", RegexOption.IGNORE_CASE)
private val clause = Regex("""^(?:\p{L}+\s+)?(?:those|people|participants|students|pupils|patients|adults|children|volunteers|learners|users|workers|nurses|\p{L}+s)\s+(?:who|that)\s+(?:(?:had\s+|were\s+|only\s+)?(?:used|did|received|took|had|given|got|practised|practiced|in|on|assigned to)\s+)?(?:the\s+|a\s+)?(.*)$""", RegexOption.IGNORE_CASE)
private val lead = Regex("""^(?:[\s,;:–—-]|(?:and|or|but|versus|vs\.?|against|while|whereas|than|compared (?:with|to)|in comparison (?:with|to)|as opposed to|the|a|an|only|just|about|that)\b)+""", RegexOption.IGNORE_CASE)
private val marks = Regex("""^[\s¹²³⁴⁵*†‡§]+""")

private fun isVerb(word: String, at: Int) = word in verbs || at > 0 && word.length > 4 && word.endsWith("ed")

/** Who a sentence is about: the last word of the name it opens with. Blank when that is not clear. */
internal fun subject(sentence: String): String = name(sentence.trim().replace(lead, "")).takeIf(::named)?.split(' ')?.lastOrNull { !it.endsWith("ly") }.orEmpty()

/** The name a run of words opens with: up to a verb, a joining word or a mark. */
private fun name(words: String): String {
    val run = words.trim().split(Regex("""[,;:.()\[\]¹²³*†‡]""")).first().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val out = mutableListOf<String>()
    for ((i, w) in run.withIndex()) { val low = w.lowercase(); if (low in joins || isVerb(low, i)) break; if (i > 0 && w in setOf("in", "with", "for", "of", "on", "a", "the", "their")) break; out += w }
    return out.joinToString(" ")
}

private fun named(label: String) = label.isNotBlank() && label.split(' ').size <= 7 && label.none(Char::isDigit) && '%' !in label &&
    label.lowercase().split(' ').let { w -> w.none { it in joins } && w[0] !in setOf("in", "of", "on", "at", "by", "for", "with", "among", "it", "they", "this", "these", "those", "there", "which", "one", "both", "each") } &&
    Window.Span.entries.none { Regex("""\b${it.names}s?\b""", RegexOption.IGNORE_CASE).containsMatchIn(label) }

/** The group named after a number: “72% of items with practice”, “4.8% (manual entry)”, “of the yoga group”. The flag says it names only what was counted. */
private fun right(rest: String): Pair<String, Boolean>? {
    val text = rest.replace(marks, "").trimStart()
    Regex("""^\(([^)\d%]{2,60})\)""").find(text)?.let { m -> return m.groupValues[1].trim().takeIf(::named)?.let { it to false } }
    fun group(words: String): String = clause.find(words)?.let { name(it.groupValues[1]) } ?: name(words)
    ofGroup.find(text)?.let { m ->
        val body = m.groupValues[1]
        inner.find(body)?.takeIf { i -> i.groupValues[1].lowercase().split(' ').filter { it.isNotEmpty() }.let { w -> w.none { it in joins } && w.withIndex().none { (n, x) -> isVerb(x, n) } } }
            ?.let { i -> group(i.groupValues[2]).takeIf(::named)?.let { return it to false } }
        return (if (Regex("^those\\s", RegexOption.IGNORE_CASE).containsMatchIn(body)) group(body) else name(body)).takeIf(::named)?.let { it to true }
    }
    direct.find(text)?.let { m -> return group(m.groupValues[1]).takeIf(::named)?.let { it to false } }
    return null
}

/** The group named before a number: the subject of its clause, or what stands before “(12%)”. */
private fun left(before: String): String? {
    if (before.trimEnd().endsWith("(")) {
        val words = before.trimEnd().dropLast(1).trim()
        return words.split(Regex("""(?:^|\s)(?:in|for|with|than|the|of|to|and|versus|vs\.?|against|among|a)\s|[,;:]""", RegexOption.IGNORE_CASE)).last().trim().replace(lead, "").takeIf(::named)
    }
    val whole = before.trim().trimEnd(',').substringAfterLast(", ").replace(lead, "")
    // “In the trial the spaced group scored”: the subject starts after the opening phrase.
    val subject = if (Regex("""^(?:in|at|by|among|within|during|for|on)\s""", RegexOption.IGNORE_CASE).containsMatchIn(whole)) whole.substringAfterLast(" the ", "") else whole
    return (clause.find(subject)?.let { name(it.groupValues[1]) } ?: name(subject)).takeIf { it != subject.trim() && named(it) }
}

/**
 * Pairs of percentages that a text compares, in sentences and in small tables. Labels come from the words
 * beside each number; one that cannot be read is left blank for the person to fill in.
 */
fun proposals(text: String): List<Proposal> {
    synchronized(pages) { pages[text] }?.let { return it }
    return propose(text).also { synchronized(pages) { pages[text] = it } }
}
/** What was read from the pages looked at last. The same pages are asked about once for every comparison in a project. */
private val pages = object : LinkedHashMap<String, List<Proposal>>(64, .75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, List<Proposal>>?) = size > 2000 }
private fun propose(text: String): List<Proposal> {
    val limits = paragraphs(text.lines()).flatMap(::sentences).filter { limit.containsMatchIn(it) && !amount.containsMatchIn(it) }.joinToString(" ")
    val rows = tables(text)
    val lines = text.lines()
    // A sentence may wrap over lines; a table row must not be read as part of one.
    val prose = lines.filterIndexed { i, _ -> rows.none { i in it.second } }
    return (paragraphs(prose).flatMap(::sentences).mapNotNull(::pair) + rows.map { it.first }).map { it.copy(limits = limits) }
        .distinctBy { p -> Triple(p.finding.key, p.finding.first.value to p.finding.second.value, p.finding.window?.words) }
}

/** Joins wrapped lines, but not a heading to the sentence under it: a short line without an end, before a capital. */
internal fun paragraphs(lines: List<String>): List<String> = buildList {
    val now = StringBuilder()
    for (line in lines.map(String::trim)) {
        val last = now.split('\n').last()
        if (line.isEmpty() || last.isNotEmpty() && last.length < 48 && last.last() !in ".,;:" && line.first().isUpperCase()) { add(now.toString()); now.clear() }
        if (now.isNotEmpty()) now.append('\n')
        now.append(line)
    }
    add(now.toString())
}.map { it.replace('\n', ' ') }.filter { it.isNotBlank() }

private val goesOn = setOf("vs", "approx", "ca", "cf", "e.g", "i.e", "eg", "ie", "viz", "resp", "incl", "Dr", "Mr", "Mrs", "Prof")
private val numbered = setOf("no", "nos", "p", "pp", "fig", "figs", "eq", "eqs", "ch", "sec", "vol", "tab", "ref", "refs")
/** Whether the full stop at [at] belongs to a shortened word and ends no sentence: “72% vs. 58%”, “Lee et al. found”, “Fig. 3”. */
internal fun shortened(text: String, at: Int): Boolean {
    if (text.getOrNull(at) != '.') return false
    val before = text.substring(maxOf(0, at - 60), at); val word = before.takeLastWhile { it.isLetter() || it == '.' }
    val rest = text.substring(at + 1, minOf(text.length, at + 60)).trimStart(); val next = rest.firstOrNull() ?: return false
    // "It took 30 sec. 72% recalled it." is two sentences: seconds were counted, or a percentage begins the next one. "Ch. 4 sec. 2" is a place.
    val counted = word.lowercase() == "sec" && before.removeSuffix(word).trimEnd().let { b -> b.lastOrNull()?.isDigit() == true && !b.dropLastWhile { it.isDigit() || it == '.' }.trimEnd().endsWith('.') }
    if (word.lowercase() in numbered && (counted || Regex("""^\d+(?:\.\d+)?\s?%""").containsMatchIn(rest))) return false
    return word in goesOn || word.lowercase() in goesOn || word.lowercase() in numbered && next.isDigit() || word.lowercase() in setOf("al", "etc") && !next.isUpperCase()
}
internal fun sentences(text: String): List<String> =
    Regex("""(?<=[.!?])\s+(?=[\p{Lu}\p{Lo}\d“"])""").findAll(text).filter { !shortened(text, it.range.first - 1) }.fold(mutableListOf(0)) { cuts, m -> cuts.also { it += m.range.first } }
        .let { cuts -> cuts.zip(cuts.drop(1) + text.length) { a, b -> text.substring(a, b) } }.map { it.trim().replace(Regex("\\s+"), " ") }.filter { it.isNotEmpty() }

private fun population(text: String) = people.find(text)?.let { m ->
    if (m.groupValues[3].isNotEmpty()) "${m.groupValues[3]} ${m.groupValues[4].ifEmpty { "participants" }}" else m.value.replace(Regex("\\s+"), " ").replace(Regex("""\s+(?:recalled|scored)$"""), "")
}.orEmpty()

private fun pair(sentence: String): Proposal? {
    val found = amount.findAll(sentence).toList()
    if (found.size != 2) return null
    val between = sentence.substring(found[0].range.last + 1, found[1].range.first)
    val opening = sentence.substring(0, found[0].range.first)
    // “From 40% to 55%” is one group changing, and “between 40% and 55%” or “40–55%” is a range: nothing is compared.
    if (Regex("""^\s*(?:to|–|—|-|through)\s*$""").matches(between) || Regex("""\bfrom\s*$""", RegexOption.IGNORE_CASE).containsMatchIn(opening) && Regex("""\bto\s*$""").containsMatchIn(between) || Regex("""\bbetween\s*$""", RegexOption.IGNORE_CASE).containsMatchIn(opening) && between.trim() == "and") return null
    val readings = found.mapIndexed { i, m ->
        val rest = sentence.substring(m.range.last + 1, found.getOrNull(i + 1)?.range?.first ?: sentence.length)
        val before = if (i == 0) opening else between
        val after = right(rest)
        // Between two numbers, what belongs to the second one starts after the word that joins them.
        val own = if (i == 0 || before.trimEnd().endsWith("(")) before else before.split(Regex("""\b(?:and|versus|vs|against|while|whereas|but|compared with|compared to|than)\b|[,;]""", RegexOption.IGNORE_CASE)).last()
        // “Relapse occurred in 18% of the yoga group” names the group after the number; “drivers earned it in 22% of shifts” before it.
        val counted = after?.second == true && Regex("""^\s*of\s+(?:the|those|these|all)\s""", RegexOption.IGNORE_CASE).containsMatchIn(rest) &&
            Regex("""\b(?:in|among|for|of|by)\s*$""", RegexOption.IGNORE_CASE).containsMatchIn(before)
        val place = if (after == null || after.second) Regex("""^\s*(?:in|among|for|with)\s+(?:the\s+)?([^,\d]{3,60}),\s*$""", RegexOption.IGNORE_CASE).find(own)?.groupValues?.get(1)?.trim()?.takeIf(::named) else null
        val subject = place ?: if (after == null || after.second && !counted) left(own) else null
        Reading((if (after?.second == true) subject ?: after.first else after?.first ?: subject).orEmpty(), BigDecimal(m.groupValues[1]), "%")
    }.let { r -> if (r[0].label.isNotEmpty() && plainer(r[0].label) == plainer(r[1].label)) r.map { it.copy(label = "") } else r }
    return Proposal(Finding(readings[0], readings[1], Window.all(sentence, points = true).firstOrNull()?.second, population(sentence)), sentence)
}

private val row = Regex("""^\s*(\p{L}[^\d%|:]*?)[\s|:]+((?:\d+(?:\.\d+)?\s*%?[\s|]*)+)$""")

/** Two rows of numbers under an optional line of times: “Rereading 58% 50%”. Returns each column and the lines used. */
private fun tables(text: String): List<Pair<Proposal, IntRange>> {
    val lines = text.lines()
    fun header(line: String) = Window.all(line, points = true).let { times -> Regex("""\d+(?:\.\d+)?""").findAll(line).all { n ->
        times.any { n.range.first in it.first } || n.value.toIntOrNull()?.let { it in 1800..2100 } == true } }
    return lines.indices.mapNotNull { i -> row.matchEntire(lines[i])?.takeIf { !header(lines[i]) }?.let { i to it } }.zipWithNext().flatMap { (a, b) ->
        if (b.first != a.first + 1) return@flatMap emptyList()
        fun cells(m: MatchResult) = Regex("""\d+(?:\.\d+)?""").findAll(m.groupValues[2]).map { BigDecimal(it.value) }.toList()
        val top = cells(a.second); val low = cells(b.second)
        if (top.size != low.size || top.size > 4) return@flatMap emptyList()
        val head = lines.subList(maxOf(0, a.first - 3), a.first)
        if ('%' !in lines[a.first] && head.none { '%' in it || "percent" in it.lowercase() }) return@flatMap emptyList()
        // The times over the columns, or one time in the caption for a single column.
        val times = head.asReversed().map { Window.all(it, points = true).map { w -> w.second } }.firstOrNull { it.size == top.size }
        val quote = (head.filter { it.isNotBlank() } + lines[a.first] + lines[b.first]).joinToString("\n") { it.trim() }
        top.indices.map { c ->
            Proposal(Finding(Reading(a.second.groupValues[1].trim(), top[c], "%"), Reading(b.second.groupValues[1].trim(), low[c], "%"),
                times?.get(c), population(head.joinToString(" "))), quote) to (a.first..b.first)
        }
    }
}
