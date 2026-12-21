package folio.research

import folio.Excerpt

/*
 * Reading counts from a source, and reading a sentence as something that can be tested. Both only propose: a person
 * confirms the counts and the three conditions, and can say what a sentence means when Folio cannot tell.
 */

// ---- Whole numbers, in figures or words ----

private val ones = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
private val tens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
private val wordy = (ones + tens + listOf("hundred", "thousand")).joinToString("|")
private val whole = Regex("""(?<![\p{L}\p{N}.,])(?:(\d{1,3}(?:,\d{3})+|\d+)(?![\p{N}]|[.,]\d|\s?%|\s?per ?cent|st\b|nd\b|rd\b|th\b)|((?:$wordy)(?:(?:[\s-]+(?:and\s+)?)(?:$wordy))*)(?!\p{L}))""", RegexOption.IGNORE_CASE)

internal class Whole(val range: IntRange, val value: Long, val spelled: Boolean, /** 1,910 has a comma and no year has one. */ private val comma: Boolean = false) { val year get() = value in 1800..2100 && !spelled && !comma }
internal fun wholes(text: String): List<Whole> = whole.findAll(text).mapNotNull { m ->
    if (m.groupValues[1].isNotEmpty()) m.groupValues[1].replace(",", "").toLongOrNull()?.let { Whole(m.range, it, false, ',' in m.value) } else unspell(m.groupValues[2])?.let { Whole(m.range, it, true) }
}.toList()

internal fun unspell(words: String): Long? {
    var sum = 0L; var part = 0L; var last = Long.MAX_VALUE
    for (w in words.lowercase().split(Regex("[\\s-]+")).filter { it != "and" }) {
        val v = ones.indexOf(w).takeIf { it >= 0 }?.toLong() ?: tens.indexOf(w).takeIf { it >= 0 }?.let { (it + 2) * 10L }
        when {
            v != null -> { if (part % 100 != 0L && !(part % 100 >= 20 && part % 10 == 0L && v < 10 && v > 0) || v >= last) return null; part += v; last = if (v >= 20) 10 else 0 }
            w == "hundred" -> { if (part !in 1..9) return null; part *= 100; last = Long.MAX_VALUE }
            else -> { if (part == 0L || sum > 0) return null; sum = part * 1000; part = 0; last = Long.MAX_VALUE }
        }
    }
    return sum + part
}

internal fun spell(n: Long): String = when {
    n < 0 || n > 999_999 -> "%,d".format(java.util.Locale.ROOT, n)
    n < 20 -> ones[n.toInt()]
    n < 100 -> tens[(n / 10).toInt() - 2] + if (n % 10 == 0L) "" else "-" + ones[(n % 10).toInt()]
    n < 1000 -> ones[(n / 100).toInt()] + " hundred" + if (n % 100 == 0L) "" else " and " + spell(n % 100)
    else -> spell(n / 1000) + " thousand" + if (n % 1000 == 0L) "" else (if (n % 1000 < 100) " and " else " ") + spell(n % 1000)
}

// ---- Two counts in a source ----

/** Counts found in a text, for checking. [says] quotes what speaks for a condition and [warns] what speaks against one. Neither decides it. */
data class PairedProposal(val paired: Paired, val quote: String, val says: Map<Condition, String> = emptyMap(), val warns: Map<Condition, String> = emptyMap())
/** One row found in another record. */
data class RowProposal(val row: Row, val quote: String)

private const val PEOPLE = "people|persons|students|pupils|participants|patients|adults|children|respondents|volunteers|subjects|learners|women|men|readers|workers|households|nurses|teachers|infants|mothers|drivers|farmers|employees|staff|members|schools|shops|plants|trees|animals|mice|sheep|cattle|sites|users|players|runners|residents|voters|customers|tenants|companies|teams"
private val crowd = Regex("""^\s+((?:\p{L}[\p{L}-]*\s+){0,2}?)($PEOPLE)\b""", RegexOption.IGNORE_CASE)
/** “of the town's 120”, “out of 80”, “of the same 45”: a number of people that others are taken from. */
private val among = Regex("""(?<![\p{L}\p{N}])(?:out\s+)?of\s+(?:all\s+)?(?:(?:the|these|those|its|their|our|a)\s+)?(?:\p{L}+['’]s?\s+)?(?:(?:same|total|whole)\s+)?(?:(?:panel|group|total|sample|cohort|squad|class)\s+of\s+)?$""", RegexOption.IGNORE_CASE)
private val groupLead = Regex("""\b(?:same|all|these|those|among|followed|asked|tested|counted|studied|interviewed|surveyed|visited|reviewed|['’]s|(?:panel|group|total|sample|cohort|squad|class)\s+of(?:\s+the)?|(?:among|for|with)\s+(?:the\s+|these\s+)?(?:\p{L}+['’]s\s+)?)\s*(?:the\s+|these\s+|same\s+)*$""", RegexOption.IGNORE_CASE)
private val groupTail = Regex("""^\s+\p{L}+(?:\s+\p{L}+)?\s+(?:who\s+|that\s+)?(?:took|sat|were\s+(?:asked|tested|followed|counted|surveyed|studied|enrolled|weighed)|completed|did|answered|started|surveyed|registered)\b""", RegexOption.IGNORE_CASE)
private val things = Regex("""^\s+(?:\p{L}[\p{L}-]*\s+){0,2}?\p{Ll}{2,}s\b""")
/** A number that names something or measures something, and does not count anyone. */
private val label = Regex("""\b(?:pages?|p\.|tables?|figures?|rooms?|wave|round|week|day|season|items?|phase|stage|groups?|grade|block|step|no\.|number|version|section|chapter|question|above|below|under|aged?|type|level|(?:limit|threshold|cut-off|mark|score|age|speed)\s+(?:was|is|of|at))\s+$""", RegexOption.IGNORE_CASE)
private val measured = Regex("""^\s*(?:(?:-|\s)?(?:pounds|dollars|euros|rupees|kilos?|kg|km|metres|meters|miles|grams|litres|points|marks|percent)\b|\s+(?:tests|times|rounds|surveys|visits|exams|questions|groups|waves|school\s+years?|years?|weeks?|months?|days?|hours?|minutes?)\b)""", RegexOption.IGNORE_CASE)
private val gone = Regex("""^\s+(?:(?:of\s+(?:them|these|the\s+(?:\p{L}+|[\d,]+))|$PEOPLE)\s+)?(?:(?:have|had|were|was)\s+)?(?:since\s+)?(?:died|dropped\s+out|withdrew|withdrawn|lost|missing|absent|retired|moved\s+away|did\s+not\s+return|left\s+(?:the|before))\b""", RegexOption.IGNORE_CASE)
private val rough = Regex("""\b(?:about|around|roughly|nearly|almost|approximately|some|over|more than|less than|fewer than|at least|at most|up to|between|an estimated|~)\s*$""", RegexOption.IGNORE_CASE)
/** Not two results: a plan, a share, an average, or numbers that were adjusted. */
private val unfit = Regex("""%|\bper\s?cent\b|\bper\s+(?:100|1,?000|hundred|thousand)\b|\bweighted\b|\b(?:aims?|aimed|hopes?|plans?|planned|expects?|expected|intends?|projected|forecast|targets?)\s+(?:for|to|of)\b|\b(?:mean|average|median)\s+of\b|\bwill\s+(?:have|be)\b|\b(?:fresh|new|another|different|separate)\s+(?:\p{L}+\s+)?sample\s+of\b""", RegexOption.IGNORE_CASE)
private const val MONTH = "january|february|march|april|may|june|july|august|september|october|november|december"
private const val TERM = "spring|summer|autumn|winter|season|year|month|week|term|wave|round|visit|test|exam|survey|count|check|quiz|phase|stage|sitting|meeting|session|election|quarter|check-?up"
private val occasion = Regex("""\b((?:today|now|currently|at\s+present|(?:a|one|two|three|four|five|six|seven|eight|nine|ten|twenty|\d+)\s+(?:years?|decades?|months?|weeks?)\s+(?:ago|earlier|later))|(?:(?:on|in|at|for|during|by|since|until)\s+)?(?:the\s+)?(?:(?:19|20)\d\d\s+(?:$TERM)|(?:last|this|next)\s+(?:$MONTH)|(?:(?:first|second|third|final|last|next|this|previous|initial|earlier|later|follow-up|mid|early|late)\s+)+(?:$TERM|time|one)s?|(?:(?:term|season|year|month|week|wave|round|visit|phase|stage|quarter)\s+(?:one|two|three|four|\d{1,3})(?!\s+(?!(?:and|but|to|or)\b)\p{L}))|(?:$MONTH)(?:\s+(?:19|20)\d\d)?|(?:spring|summer|autumn|winter)(?:\s+(?:19|20)\d\d)?|baseline|follow-up|enrolment|resit|pre-season|midseason|first|second|the\s+end|the\s+start|(?:19|20)\d\d)|(?:before|after)(?:\s+(?:the\s+|a\s+)?\p{L}+)?(?!\p{L}))\b""", RegexOption.IGNORE_CASE)
private val notOutcome = setOf("asked", "tested", "studied", "surveyed", "followed", "given", "interviewed", "visited", "enrolled", "different", "points", "least", "most", "than")
private val pointing = Regex("""\b(?:it|them|one|did|so|do|that|were|was|could|can|have|had|has)\b""", RegexOption.IGNORE_CASE)

private val says = mapOf(
    Condition.MATCHED to Regex("""\b(?:the|those|these) same (?:\d[\d,]*|\p{L}+)(?:\s+\p{L}+)?|\bmatched\b|\beach (?:\p{L}+ )?(?:took|sat|did) (?:both|two)\b|\bin both (?:waves|rounds|surveys|years)\b|\bof (?:these|those) \d[\d,]*(?:\s+\p{L}+)?|\bsat it again\b""", RegexOption.IGNORE_CASE),
    Condition.MEANING to Regex("""\bthe same (?:pass mark|definition|criteri\p{L}+|rule|standard|threshold|cut-off|questions?)\b""", RegexOption.IGNORE_CASE),
    Condition.COMPLETE to Regex("""\b(?:all|every one) (?:of them |\p{L}+ )?(?:took|sat|completed|returned|answered|were counted)\b[^.;]{0,24}|\b(?:nobody|no one|none(?: of (?:them|the \p{L}+))?) (?:was |were |had )?(?:missing|lost|absent|dropped out|withdrew|left)\b""", RegexOption.IGNORE_CASE))
private val warns = mapOf(
    Condition.MATCHED to Regex("""\b(?:a |an )?(?:different|another|other|new|fresh|separate|second) (?:group|class|cohort|sample|set|\d[\d,]*)(?: of)?(?: \p{L}+)?|\bdifferent (?:$PEOPLE)\b|\bunmatched\b|\b(?:many|some|several|\d+)?\s*new (?:$PEOPLE)\b|\b(?:refreshed|replaced) with\b""", RegexOption.IGNORE_CASE),
    Condition.MEANING to Regex("""\b(?:pass mark|definition|criteri\p{L}+|threshold|cut-off|rule|test|standard)\s+(?:was|were|had been)?\s*(?:changed|lowered|raised|revised|redefined)\b|\b(?:changed|lowered|raised|revised|redefined) (?:the )?(?:pass mark|definition|criteri\p{L}+|threshold|cut-off|rule)\b|\b(?:new|old|revised|lower|higher|different|stricter|looser)\b,? (?:\p{L}+,? ){0,2}(?:pass mark|definition|criteri\p{L}+|threshold|cut-off|rule|standard|scheme|scale|grading)\b|\bharder\b|\beasier\b""", RegexOption.IGNORE_CASE),
    Condition.COMPLETE to Regex("""\b(?:\d+|\p{L}+) (?:\p{L}+ )?(?:dropped out|died|withdrew|were lost|was lost|did not return|were missing|was missing|were absent|was absent|left (?:the|before))\b|\bnot (?:tested|counted|included|present)\b|\blost to follow-up\b|\bdrop-?outs?\b|\bmissing (?:data|results?)\b|\bweighted\b|\bestimated\b|\bapproximately\b|\broughly\b|\brounded\b|\babout \d+""", RegexOption.IGNORE_CASE))

/** Two exact counts of one named group, with what the passage says for and against comparing them. */
fun pairedCounts(text: String): List<PairedProposal> {
    val sentences = paragraphs(text.lines()).flatMap(::sentences)
    val out = mutableListOf<PairedProposal>()
    var i = 0
    while (i < sentences.size) {
        var taken = 0
        for (n in 1..3) {
            if (i + n > sentences.size) break
            val block = sentences.subList(i, i + n).joinToString(" ")
            if (block.length > 1_200) break
            val found = pairIn(block) ?: continue
            // What speaks against it may stand in the sentences around, so a little more is read for that.
            val near = sentences.subList(maxOf(0, i - 1), minOf(sentences.size, i + n + 2)).joinToString(" ")
            // “Nobody was lost” is not a loss.
            fun hits(of: Map<Condition, Regex>, against: Boolean) = of.mapNotNull { (c, r) -> r.findAll(near).firstOrNull { !against || !denied.containsMatchIn(near.substring(0, it.range.first)) && !denial.containsMatchIn(it.value) }?.let { c to it.value.trim() } }.toMap()
            out += PairedProposal(found, tight(block, text) { pairIn(it) == found }, hits(says, false), hits(warns, true)); taken = n; break
        }
        i += maxOf(1, taken)
    }
    return out.distinctBy { listOf(it.paired.total, it.paired.before, it.paired.after, it.paired.outcome) }
}

private val denial = Regex("""^(?:no|not(?!\s+(?:tested|counted|included|present))|none|nobody|never|neither|without)\b""", RegexOption.IGNORE_CASE)
private val denied = Regex("""\b(?:no|not|none|nobody|never|neither|without)\s+(?:\p{L}+\s+)?$""", RegexOption.IGNORE_CASE)

/** The sentence, and the same from each later line that does not continue the one before it. */
private fun starts(quote: String, text: String): List<String> {
    val lines = text.lines().map { it.trim().replace(Regex("\\s+"), " ") }.filter { it.length > 2 }
    return listOf(quote) + quote.indices.filter { i -> i > 0 && quote[i - 1] == ' ' && (quote[i].isDigit() || quote[i].isUpperCase()) && lines.any { l -> val n = minOf(l.length, quote.length - i); n > 2 && quote.regionMatches(i, l, 0, n) } &&
        !Regex("""(?:\b(?:that|the|of|and|or|if|not|no|by|to|in|on|at|a|an|for|with|only|about|nearly|around|than|between|from|is|was|were|are)|[,:;–—-])\s$""", RegexOption.IGNORE_CASE).containsMatchIn(quote.substring(0, i)) }.map(quote::substring)
}

/** A heading has no full stop, so it runs into the sentence under it. The quote starts at the last line from which it still says the same. */
private fun tight(quote: String, text: String, same: (String) -> Boolean): String {
    val starts = text.lines().map { it.trim().replace(Regex("\\s+"), " ") }.filter { it.length > 2 }
    return quote.indices.reversed().filter { i -> i > 0 && quote[i - 1] == ' ' && starts.any { l -> val n = minOf(l.length, quote.length - i); n > 2 && quote.regionMatches(i, l, 0, n) } }
        .map { quote.substring(it) }.firstOrNull(same) ?: quote
}

private fun pairIn(passage: String): Paired? {
    val block = passage.replace(Regex("""\(\s*\d+(?:\.\d+)?\s?(?:%|per ?cent)\s*\)""")) { " ".repeat(it.value.length) }
    if (unfit.containsMatchIn(block)) return null
    fun before(n: Whole) = block.substring(0, n.range.first)
    fun after(n: Whole) = block.substring(n.range.last + 1)
    val times = occasion.findAll(block).toList()
    val numbers = wholes(block).filter { n -> Window.all(block, points = true).none { (r, _) -> n.range.first in r } && times.none { n.range.first in it.range && it.value.trim() != n.value.toString() } && (!label.containsMatchIn(before(n)) || Regex("^\\s+of\\b").containsMatchIn(after(n)) || Regex("""\b(?:(?:19|20)\d\d|first|second|last|this|next|previous)\s+\p{L}+\s+$""", RegexOption.IGNORE_CASE).containsMatchIn(before(n))) && !measured.containsMatchIn(after(n)) && !gone.containsMatchIn(after(n)) &&
        !Regex("""[£$€]\s?$""").containsMatchIn(before(n)) && !(n.spelled && n.value == 1L && !Regex("^\\s+of\\b").containsMatchIn(after(n)) && crowd.find(after(n)) == null) && !(n.year && !among.containsMatchIn(before(n)) && crowd.find(after(n)) == null) }
    // The size of the group: what other numbers are said to be out of, or a number of people who were followed. Two sizes are two groups.
    val outOf = numbers.filter { among.containsMatchIn(before(it)) }; if (outOf.map { it.value }.distinct().size > 1) return null
    val group = outOf.firstOrNull() ?: numbers.firstOrNull { n -> (crowd.find(after(n)) != null || things.containsMatchIn(after(n)) && groupLead.containsMatchIn(before(n))) && (groupLead.containsMatchIn(before(n)) || groupTail.containsMatchIn(after(n))) } ?: return null
    if (rough.containsMatchIn(before(group))) return null
    val counts = numbers.filter { n -> n !in outOf && n !== group && !(n.value == group.value && (crowd.find(after(n)) != null || groupLead.containsMatchIn(before(n)))) }.let { c -> if (c.size > 2) c.filter { it.value != group.value } else c }
    if (counts.size != 2 || counts.any { rough.containsMatchIn(before(it)) || it.value > group.value && group.value > 0 && outOf.isEmpty() }) return null
    val (a, b) = counts
    // What they are called: the words after their number, wherever it is given.
    val people = (listOf(group) + numbers.filter { it.value == group.value }).firstNotNullOfOrNull { n -> crowd.find(after(n))?.let { (it.groupValues[1] + it.groupValues[2]).trim().lowercase().takeIf { w -> w.split(' ').size < 3 && pointing.find(w) == null } } ?: Regex("""^\s+((?:\p{Ll}+\s+)?\p{Ll}{2,}s)\b""").find(after(n))?.groupValues?.get(1)?.takeIf { w -> w.split(Regex("\\s+")).none { it in setOf("was", "has", "is", "this", "its", "had", "were", "of", "who", "in", "at") } } } ?: "people"
    if (Regex("""\b(?:fresh|new|another|different|separate)\s+(?:sample|group|set|class|cohort|panel)\s+of\b""", RegexOption.IGNORE_CASE).containsMatchIn(block.substring(a.range.last, b.range.first))) return null
    val between = block.substring(a.range.last + 1, b.range.first); val tail = after(b)
    val named = when_(block, a, b, times)
    // “The number who passed rose from 50 to 60.”
    val rose = Regex("""\b(?:number|total|count|figure)\s+(?:of\s+(?:the\s+)?(?:[\d,]+\s+)?(?:\p{L}+\s+){1,3}?)?(?:(who|that)\s+)?(were\s+|was\s+)?((?:\p{L}[\p{L}'-]*\s+){1,5}?)(?:had\s+)?(?:rose|fell|went|grew|dropped|increased|decreased|risen|fallen|climbed)[^.]*?from\s*$""", RegexOption.IGNORE_CASE).find(before(a))
    if (rose != null && Regex("""^\s*(?:(?:at|in|on)\s+[\p{L}\d -]+?\s+)?to\s*$""", RegexOption.IGNORE_CASE).matches(between)) {
        val word = rose.groupValues[3].trim().lowercase(); val ing = rose.groupValues[1].isEmpty() && word.substringBefore(' ').endsWith("ing")
        return Paired(people, group.value, if (ing && ' ' !in word) word.dropLast(3) + "ed" else word, rose.groupValues[2].isNotBlank() || ing && ' ' in word, named.first, a.value, named.second, b.value)
    }
    val one = outcome(between, people); val two = outcome(tail.split(Regex("""\.(?!\d)|;""")).first(), people)
    val told = one ?: two ?: return null
    // Two different things were counted: not a comparison of one outcome.
    if (one != null && two != null && !pointing.containsMatchIn(two.first)) {
        fun stems(w: String) = w.split(' ').filter { it.length > 2 && it !in setOf("the", "with", "for", "had", "were", "and") }.map { it.take(4) }.toSet()
        val x = stems(one.first); val y = stems(two.first); if ((x intersect y).isEmpty() || (x - y).isNotEmpty() && (y - x).isNotEmpty() && x.size < 4) return null
    }
    val swap = Regex("""\b(?:up|down|compared\s+with|compared\s+to|against)\s*(?:from\s*)?$""", RegexOption.IGNORE_CASE).containsMatchIn(between) || recent.containsMatchIn(named.first) && !recent.containsMatchIn(named.second) || ago.containsMatchIn(named.second) && !ago.containsMatchIn(named.first) || years(named.first)?.let { y -> years(named.second)?.let { it < y } } == true
    return if (swap) Paired(people, group.value, told.first, told.second, named.second.takeIf { it != "second time" } ?: "first time", b.value, named.first.takeIf { it != "first time" } ?: "second time", a.value)
    else Paired(people, group.value, told.first, told.second, named.first, a.value, named.second, b.value)
}
private val recent = Regex("""\b(?:today|now|currently|at present)\b""", RegexOption.IGNORE_CASE); private val ago = Regex("""\b(?:ago|earlier|last)\b""", RegexOption.IGNORE_CASE)
private fun years(t: String) = Regex("""(?:19|20)\d\d""").find(t)?.value?.toInt()

/** What was counted, in the passage's own words: “passed”, “were on temporary contracts”. The person sees and can change it. */
private fun outcome(after: String, people: String): Pair<String, Boolean>? {
    var s = after.trimStart(); fun cut(r: String) { s = s.replaceFirst(Regex("^(?:$r)", RegexOption.IGNORE_CASE), "").trimStart() }
    cut("""(?:out\s+)?of\s+(?:all\s+)?(?:(?:the|these|those|its|their)\s+)?(?:\p{L}+['’]s?\s+)?(?:same\s+)?(?:panel|them|[\d,]+|[\p{L}-]*(?:hundred|thousand|ty|teen)[\p{L}\s-]*?(?=\s))\b"""); cut(Regex.escape(people) + "\\b"); cut("(?:$PEOPLE)\\b"); cut("""(?:in|from|of)\s+the\s+\p{L}+(?=\s)"""); cut("who\\s")
    cut("(?:had|have|has)\\s+(?=\\p{L}+(?:ed|en|n|t)\\b)"); cut("also\\s|still\\s|then\\s")
    val state = Regex("""^(?:were|was|are|is|had been|have been)\s+(?:still\s+|also\s+)?""", RegexOption.IGNORE_CASE).find(s); s = s.substring(state?.range?.last?.plus(1) ?: 0)
    val end = listOfNotNull(occasion.find(s)?.range?.first, Regex("""[.,;:(]|\b(?:and|but|while|whereas|compared|than|when|using|though|did)\b|\d""", RegexOption.IGNORE_CASE).find(s)?.range?.first).minOrNull() ?: s.length
    val words = s.substring(0, end).trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(6).dropLastWhile { it in setOf("in", "on", "at", "by", "the", "a", "to", "of", "for", "both", "had") }
    if (words.isEmpty() || words[0].length < 2 || words[0] in notOutcome || !words[0][0].isLetter() || Regex("^(?:$PEOPLE)$").matches(words[0])) return null
    if (Regex("""^(?:took|taken|sat)\s+(?:part|both|two|the\s+(?:same\s+)?(?:$TERM))\b""").containsMatchIn(words.joinToString(" ")) || words.joinToString(" ") in setOf("took", "taken", "sat")) return null
    if (state == null && words[0] in setOf("in", "at", "on", "by", "from", "to", "the", "a", "with", "of")) return null
    return words.joinToString(" ") to (state != null)
}

/** When each count was made, as the passage names it: two names in order, or the nearest to each. */
private fun when_(block: String, a: Whole, b: Whole, times: List<MatchResult>): Pair<String, String> {
    fun clean(m: MatchResult) = m.groupValues[1].trim().replace(Regex("""^(?:on|at|for|during|by|since)\s+""", RegexOption.IGNORE_CASE), "").replace(Regex("""^the\s+""", RegexOption.IGNORE_CASE), "").let { if (Regex("""^(?:19|20)\d\d$""").matches(it)) "in $it" else it }.replaceFirstChar { if (it == 'I') 'i' else it }
    val said = times.filter { !(it.range.first <= a.range.first && a.range.first <= it.range.last) && !(it.range.first <= b.range.first && b.range.first <= it.range.last) }.distinctBy { clean(it).lowercase() }
    if (said.size == 2) return clean(said[0]) to clean(said[1])
    if (said.isEmpty()) return "first time" to "second time"
    fun near(n: Whole) = said.minByOrNull { m -> val gap = if (m.range.first > n.range.last) m.range.first - n.range.last else n.range.first - m.range.last; val inside = block.substring(minOf(m.range.first, n.range.first), maxOf(m.range.last, n.range.last)); gap + if (Regex("""[.;]\s""").containsMatchIn(inside)) 400 else 0 }
    val x = near(a); val y = near(b)
    return if (x == null || y == null || x === y) (if (said.size == 1 && (said[0].range.first > b.range.first)) "first time" to clean(said[0]) else if (said.size == 1) clean(said[0]) to "second time" else "first time" to "second time") else clean(x) to clean(y)
}

/** One exact row about the same people, from another passage. */
fun rowsIn(text: String, about: Paired): List<RowProposal> = paragraphs(text.lines()).flatMap(::sentences).mapNotNull { s ->
    // A heading runs into the sentence under it, so the reading may start at a later line, though never in the middle of a sentence.
    if (s.length > 1_200) null else starts(s, text).firstNotNullOfOrNull { t -> rowIn(t, about)?.let { RowProposal(it, t) } }
}
private fun rowIn(s: String, about: Paired): Row? {
    val size = Regex("""\s+(?:out\s+)?of\s+(?:the\s+)?(?:same\s+|these\s+|those\s+)?(\d[\d,]*)(?=\s+(?:\p{L}+\s+)?(?:$PEOPLE)\b|\s)""", RegexOption.IGNORE_CASE).find(s)
    val total = size?.groupValues?.get(1)?.replace(",", "")?.toLongOrNull()
    val plain = if (size == null) s else s.replaceRange(size.range, " ")
    val read = readClaim(plain, about) as? Said.Testable ?: return null
    if (read.claim.extent != Extent.EXACTLY || read.claim.also != null || read.claim.quantity in setOf(Quantity.NET, Quantity.FIRST, Quantity.SECOND)) return null
    return Row(read.claim.quantity, read.claim.number, total)
}

// ---- How confirmed counts are kept: one readable line on the passage, like the values of a comparison ----

private const val COUNTS = "Counts · "
private const val RECORD = "Record · "
private fun tidy(s: String) = s.replace('·', '-').replace('=', '-').replace(Regex("\\s+"), " ").trim()

fun Paired.line(): String = COUNTS + (listOf("${tidy(people).ifBlank { "people" }} = $total", "${if (state) "were" else "did"} ${tidy(outcome)}", "${tidy(first).ifBlank { "first time" }} = $before", "${tidy(second).ifBlank { "second time" }} = $after") +
    Condition.entries.filter { it in held }.map { it.words }).joinToString(" · ")

fun Excerpt.paired(): Paired? {
    val parts = comment.lineSequence().firstOrNull { it.startsWith(COUNTS) }?.removePrefix(COUNTS)?.split(" · ")?.takeIf { it.size >= 4 } ?: return null
    fun count(s: String) = Regex("""(.+) = (-?\d{1,18})""").matchEntire(s)?.let { it.groupValues[1].trim() to it.groupValues[2].toLong() }
    val (people, total) = count(parts[0]) ?: return null; val (first, before) = count(parts[2]) ?: return null; val (second, after) = count(parts[3]) ?: return null
    val said = Regex("""(were|did) (.+)""").matchEntire(parts[1]) ?: return null
    return Paired(people, total, said.groupValues[2], said.groupValues[1] == "were", first, before, second, after, Condition.entries.filter { it.words in parts.drop(4) }.toSet())
}

private val rowWords = mapOf(Quantity.BOTH to "both", Quantity.STARTED to "only the second", Quantity.STOPPED to "only the first", Quantity.NEITHER to "neither", Quantity.CHANGED to "changed")
fun Row.line(): String = RECORD + listOfNotNull("${rowWords[quantity]} = $count", total?.let { "of = $it" }, settles?.let { "about $it" }).joinToString(" · ")
fun Excerpt.row(): Row? {
    val parts = comment.lineSequence().firstOrNull { it.startsWith(RECORD) }?.removePrefix(RECORD)?.split(" · ") ?: return null
    fun count(s: String?) = s?.let { Regex("""(.+) = (-?\d{1,18})""").matchEntire(it) }?.let { it.groupValues[1].trim() to it.groupValues[2].toLong() }
    val (name, n) = count(parts.firstOrNull()) ?: return null
    return Row(rowWords.entries.firstOrNull { it.value == name }?.key ?: return null, n, count(parts.firstOrNull { it.startsWith("of = ") })?.second, parts.firstOrNull { it.startsWith("about ") }?.removePrefix("about "))
}

/** The passage with this line kept in its observation, in place of one of the same kind. */
fun Excerpt.withLine(line: String): Excerpt = copy(comment = (comment.lines().filterNot { it.startsWith(line.substringBefore(" · ") + " · ") } + line).filter { it.isNotBlank() }.joinToString("\n"))
internal fun ownLine(line: String) = line.startsWith(COUNTS) || line.startsWith(RECORD)
