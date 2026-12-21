package folio.research

/*
 * A sentence, read as something two counts can answer. Every word has to be accounted for: what is counted, how many, which
 * time, and the small words between. One word Folio does not know is enough for it to say that it is not sure, because that
 * word may be the one that changes the meaning ("ten older students", "nobody was off it", "it is not true that").
 */
sealed class Said {
    /** [rest] is a part of the sentence that was left unread, such as “, which pleased us”. It is said, never ignored. */
    data class Testable(val claim: Claim, val rest: String = "") : Said()
    /** It already says what is only possible, so there is nothing to question. */
    object Careful : Said()
    /** About these counts, but not in a form Folio can be sure of. The person can say what it means. */
    object Unclear : Said()
    /** Not about how many changed. */
    object Other : Said()
}

/** What is said about a sentence that was not judged. Never that it follows: nothing was worked out for it. */
val Said.note: String get() = when (this) {
    is Said.Testable -> if (rest.isEmpty()) "" else "The rest of the sentence was not tested."
    Said.Careful -> "This speaks of what could be, so Folio has not tested it."
    Said.Unclear -> "Folio cannot be sure what this claims, so it has not tested it."
    Said.Other -> "This does not say how many changed, so Folio has not tested it."
}

private val careful = Regex("""\b(?:could|(?-i:may)|might|possibl[ey]|possibility|perhaps|maybe|cannot be known|not known|unknown|unclear|we do not know|leaves? room for|cannot (?:say|tell|show)|do(?:es)? not (?:say|tell|show))\b""", RegexOption.IGNORE_CASE)
private const val LONGEST = 600
private val undone = Regex("""\b(?:if|unless|except|apart from|provided|assuming|not true|untrue|false|wrong|would|will)\b""", RegexOption.IGNORE_CASE)
/** Words that limit or withdraw what was just said, so that the rest cannot be left unread. */
private val takesBack = Regex("""\b(?:not|no|never|nobody|none|but|at least|at most|or more|or less|or fewer|roughly|about|around|some|estimate[sd]?|average|only|part|half|exclud\p{L}*|except|reject\p{L}*|doubt\p{L}*|dispute\p{L}*|den(?:y|ied|ies)|claim\p{L}*|error|mistake\p{L}*|correct\p{L}*|withdr\p{L}*|revis\p{L}*|later)\b|n't\b""", RegexOption.IGNORE_CASE)
private val lead = Regex("""^\s*(?:(?:so|thus|therefore|hence|overall|in short|in total|in all|in fact|indeed|and|but|also|then|altogether|here)\b\s*[:,]?\s*|(?:(?:this|these|the|our|matched)\s+){1,2}(?:results?|totals?|figures?|counts?|numbers?|records?|lists?)\s+(?:show|shows|showed|mean|means|meant)\s+that\s+)+""", RegexOption.IGNORE_CASE)

fun readClaim(text: String, p: Paired): Said {
    if (p.outcome.isBlank()) return Said.Other
    // Nobody writes one claim this long; it is text without full stops, and reading it would only take time.
    if (text.length > LONGEST) return Said.Unclear
    val w = words(p); val t = text.replace('’', '\'').replace('‘', '\'')
    val about = w.speaksOf(t)
    if (careful.containsMatchIn(w.unhedged(t))) return if (about) Said.Careful else Said.Other
    // Figures that are only the two totals again are not a claim about who changed.
    val idle = { if (!about || restates(t, p) && !w.moves(t)) Said.Other else Said.Unclear }
    // A question claims nothing, whatever the answer is.
    if (undone.containsMatchIn(t) || '?' in t) return idle()
    val from = lead.find(t)?.range?.last?.plus(1) ?: 0; val to = t.trimEnd().trimEnd('.', '!', '?', '(', '[', ' ').length.coerceAtLeast(from)
    w.read(t, from, to)?.let { return Said.Testable(it) }
    // Two or three claims in one sentence: each has to be read, or none is.
    val joints = Regex("""\s*(?:[,;]\s*(?:and|but|while|whereas)?|\b(?:and|but|while|whereas)\b)\s+""", RegexOption.IGNORE_CASE).findAll(t.substring(0, to)).map { it.range }.filter { it.first > from }.toList()
    for (a in joints) {
        val one = w.read(t, from, a.first) ?: continue
        w.read(t, a.last + 1, to, elliptic = true)?.let { return Said.Testable(one.copy(also = it, span = one.span.first..it.span.last)) }
        for (b in joints.filter { it.first > a.last }) { val two = w.read(t, a.last + 1, b.first, elliptic = true) ?: continue
            w.read(t, b.last + 1, to, elliptic = true)?.let { return Said.Testable(one.copy(also = two.copy(also = it), span = one.span.first..it.span.last)) } }
    }
    // An aside after the claim may be left unread, as long as it holds no number of its own and takes nothing back.
    for (m in Regex("""\s*(?:,\s*(?=(?:which|because|although|though|and that)\b)|\s(?=(?:which|because|although|though)\b))""", RegexOption.IGNORE_CASE).findAll(t.substring(0, to)).filter { it.range.first > from }) {
        val rest = t.substring(m.range.first, to); if (wholes(rest).isNotEmpty() || w.moves(rest) || takesBack.containsMatchIn(rest)) continue
        w.read(t, from, m.range.first)?.let { return Said.Testable(it, rest.trim().trimStart(',', ';', ':', '(', '–', '—').trim()) }
    }
    return idle()
}

/** The sentence only gives the totals back: “50 passed the first and 60 passed the second.” */
private fun restates(text: String, p: Paired) = wholes(text).filterNot { it.year }.map { it.value }.let { v -> v.isNotEmpty() && v.all { it == p.before || it == p.after || it == p.total } }

private val known = object : LinkedHashMap<Paired, Words>(32, .75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<Paired, Words>?) = size > 24 }
private fun words(p: Paired): Words = synchronized(known) { known.getOrPut(p) { Words(p) } }

/** Everyday ways to say that someone has, gets or loses a result, where the words are not the result's own. Kept short: a word goes in only if it cannot mean something else here. */
private class Kin(val of: Regex, val noun: String = "", val have: String = "", val lack: String = "", val gain: String = "", val loss: String = "", val start: String = "", val stop: String = "")
private val kin = listOf(
    Kin(Regex("""^(?:employed|working|in work|in employment)$"""), """(?:jobs?|work|employment)""", """in\s+(?:work|employment|a\s+job)|working|worked""", """unemployed|jobless|out\s+of\s+work|not\s+(?:in\s+work|working)""", "found|landed|secured|took", """left\s+(?:their|his|her)\s+jobs?"""),
    Kin(Regex("""^passed\b"""), lack = "failed|fail|failing"), Kin(Regex("""^(?:attended|present)\b"""), lack = "missed|absent|skipped"), Kin(Regex("""^voted\b"""), lack = "abstained"),
    Kin(Regex("""^(?:lived|resided) (?:on|in|at)\b"""), start = """moved\s+(?:into|in|onto|to)""", stop = """moved\s+(?:out\s+of|out|off|away\s+from|away)"""))

private val stop = setOf("the", "a", "an", "of", "in", "on", "at", "by", "for", "to", "from", "and", "their", "its", "his", "her", "with", "time", "under", "that", "as")
private const val DET = """(?:(?:the|a|an|their|its|his|her|this|that|any|one)\s+)?"""
private const val GROUPS = "people|persons|person|ones"

private enum class Mark { T1, T2, BOTH, EITHER, NEITHER, HAVE, LACK, NEVER, START, STOP, KEPT, STAYED, CHANGE, NEW, NOT, ONLY1, ONLY2, MORE, FEWER, THAN, UP, DOWN, NET, SAME, EQUAL, REST, STILL, SINCE }
/** [loose] marks “did not pass”, which beside “both” may mean only one of them. */
private class Atom(val mark: Mark, val range: IntRange, val loose: Boolean = false, /** It says “no” or “not” itself, so that “either” after it means neither. */ val negated: Boolean = false, /** “lost it”, “held one”: something before it has to say what. */ val pointing: Boolean = false)
private class Amount(val range: IntRange, val number: Long?, val extent: Extent, val kind: Kind, val most: Long? = null) { enum class Kind { COUNT, NONE, ALL, HALF, NOT_ALL, PART, OVER_HALF, UNDER_HALF, HALF_OR_MORE, HALF_OR_LESS } }

private class Words(val p: Paired) {
    private fun rx(s: String) = Regex("""(?<![\p{L}\p{N}-])(?:$s)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
    private val parts = p.outcome.lowercase().replace('’', '\'').split(Regex("[^\\p{L}\\p{N}'-]+")).filter { it.isNotEmpty() }.let { w -> if (w.size > 1 && w[0] in setOf("could", "can")) w.drop(1) else w }
    /** “Could read music”: an ability, which is learned and lost, and whose “could” is no hedge. */
    private val ability = p.outcome.trim().lowercase().let { it.startsWith("could ") || it.startsWith("can ") }
    private val head = parts.first()
    private val objects = parts.drop(1).filter { it !in stop && it !in setOf("this", "last") }
    private val relative = kin.firstOrNull { it.of.containsMatchIn(p.outcome.lowercase()) }
    private val prepositional = head in setOf("on", "in", "at", "under", "with", "without", "off")
    private fun q(s: String) = Regex.escape(s)
    /** What the result is about, in all its words: “temporary contracts” is not just any contracts. */
    private val full: String = listOfNotNull(if (objects.isEmpty()) null else objects.mapIndexed { i, o -> if (i == objects.lastIndex) q(o.removeSuffix("s")) + "s?" else q(o) }.joinToString("""\s+(?:(?:the|a|an|of|to|for|with|on|in|at|above|below)\s+)*"""),
        if (objects.isEmpty() && !prepositional && head.length >= 7) q(head.take(maxOf(5, head.length - 3))) + "(?:ion|ication|ment|ence|ance|ship|y)?" else null, relative?.noun?.ifBlank { null }).joinToString("|").ifEmpty { "(?!)" }
    /** A shorter name counts only where it points back: “the card”, “their card”, but not “a card”. */
    private val obj: String = """(?:$DET(?:$full)${if (objects.size > 1) """|(?:the|their|its|his|her|this|that)\s+${q(objects.last().removeSuffix("s"))}s?""" else ""})"""
    private val possessed = head in setOf("had", "held", "owned", "possessed") || relative?.noun?.isNotBlank() == true || objects.isEmpty() && full != "(?!)"
    private val joined = head in setOf("belonged", "joined") || "members" in parts || "member" in parts
    private val forms: String = run {
        val ing = gerund(head); val base = ing?.removeSuffix("ing")
        // A state is named by its own word only: “trained” is not “training” or “trainers”.
        if (p.state) q(head) else listOfNotNull(q(head), ing?.let(::q), base?.let { q(it) + "(?:e|es|s|ed|en)?" }, base?.takeIf { it.length > 2 && it.last() == it[it.length - 2] }?.let { q(it.dropLast(1)) + "s?" }, if (head.endsWith("ied")) q(head.dropLast(3)) + "(?:y|ies)" else null, if (ability) q(head.removeSuffix("e")) + "(?:e|es|s|ed|d|ing)?" else null).joinToString("|")
    }
    private val rest: String = """\s+(?:(?:to|for|of|with|on|in|at)\s+)?(?:$obj|it|them|one)"""
    /** With an object the object has to be there: “learned to read” is not “learned to read music”. It may stand in “both workshops” or “the spring workshop”. */
    private val own: String = if (objects.isEmpty()) "(?:$forms)" else if (prepositional) """${q(head)}\s+(?:$obj|it)""" else """(?:$forms)(?:$rest|(?=\s+(?:(?:at|in|on)\s+)?(?:the\s+)?\p{L}+\s+${q(objects.last().removeSuffix("s"))}s?(?!\p{L})))"""
    private val holders = if (possessed && objects.isNotEmpty()) """(?:$DET(?:$full)\s+)?(?:holders?|owners?)""" else "(?!)"
    private val have: String = listOfNotNull(if (ability) """(?:could|can|(?:(?:were|was|are|is)\s+)?able\s+to)\s+(?:$own)|(?:had|have|has)\s+the\s+(?:skill|ability)""" else null, if (possessed) """(?:had|have|has|having|held|holding|with)\s+(?:$obj|it|one)|$holders""" else null, own, relative?.have?.ifBlank { null }).joinToString("|")
    private val lacks: String = listOfNotNull(if (ability) """(?:couldn't|could\s+not|cannot|can't|unable\s+to)(?:\s+(?:$own))?""" else null, if (possessed) """(?:lacked|lack|lacks|lacking|without)\s+(?:$obj|it|one)|(?:had|have|has|with|having)\s+no\s+(?:$full)""" else null, if (objects.isNotEmpty() && !p.state) """(?:$forms)\s+no\s+(?:$full)""" else null,
        if (prepositional && head == "on") """(?:off|not\s+on)\s+(?:$obj|it)""" else null, relative?.lack?.ifBlank { null }?.let { """(?:$it)(?:$rest)?""" }, if (p.state) """(?:un|non-?)(?:$forms)""" else null, """not\s+(?:$own)""", if (p.state) null else """failed\s+to\s+(?:$own)""").joinToString("|")
    private val again = """(?:(?:had|been|being|were|was|be)\s+)*"""

    private val named1 = content(p.first); private val named2 = content(p.second)
    /** “Before the course” and “after it” are told apart by before and after, and the course belongs to both. */
    private val around = "before" in named1 || "after" in named2
    private val tokens1 = if (around) named1.filter { it == "before" }.ifEmpty { named1 } else named1; private val tokens2 = if (around) named2.filter { it == "after" }.ifEmpty { named2 } else named2
    private val shared = if (around) (named1 + named2).filter { it != "before" && it != "after" && it !in tokens1 && it !in tokens2 } else named1.filter { it in named2 }
    private fun content(t: String) = t.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() && it !in stop }
    private val mine = (shared + objects.takeLast(1)).distinct()
    /** Words for the two times that fit any pair, and the ones these names share. “The first week” is not the first year. */
    private val things = (mine + listOf("time", "date", "occasion", "point", "check", "count") + if (listOf(p.first, p.second).all { Regex("(?:19|20)\\d\\d").containsMatchIn(it) }) listOf("year") else if (listOf(p.first, p.second).all { Regex("\\b(?:january|february|march|april|may|june|july|august|september|october|november|december)\\b", RegexOption.IGNORE_CASE).containsMatchIn(it) }) listOf("month") else emptyList()).distinct().joinToString("|") { q(it.removeSuffix("s")) + "s?" }
    private fun time(name: String, tokens: List<String>, other: List<String>, plain: String): String {
        // “Ten years ago” is one time and not any number of years.
        Regex("""^(\p{L}+|\d+)\s+(year|decade|month|week)s?\s+ago$""", RegexOption.IGNORE_CASE).find(name.trim())?.let { m ->
            val n = if (m.groupValues[1].lowercase() in setOf("a", "one")) 1L else m.groupValues[1].toLongOrNull() ?: unspell(m.groupValues[1]); val unit = m.groupValues[2].lowercase()
            if (n != null) return "(?:" + listOfNotNull("""(?:$n|${spell(n)}${if (n == 1L) "|a" else ""})\s+${unit}s?\s+ago""", if (n == 10L && unit == "year") """(?:a|one)\s+decade\s+ago""" else null, if (n == 1L && unit == "decade") """(?:ten|10)\s+years\s+ago""" else null).joinToString("|") + ")" }
        val own = tokens.filter { it !in other }.joinToString("|") { q(it) }; val nouns = mine.joinToString("|") { q(it.removeSuffix("s")) + "s?" }.ifEmpty { "(?!)" }
        val after = if (around) "|it" else "|one"
        return """(?:(?:on|in|at|by|from|for|during)\s+)?(?:the\s+)?(?:(?:$nouns)\s+)?(?:${if (own.isEmpty()) plain else "$own|$plain"})(?:\s+(?:of\s+)?(?:the\s+)?(?:$nouns${if (own.isEmpty()) "" else "|$own"}$after))*"""
    }
    private val t1 = time(p.first, tokens1, tokens2, "first|earlier|originally|initially|beforehand"); private val t2 = time(p.second, tokens2, tokens1, "second|later|afterwards" + if ("today" in tokens2 || "now" in tokens2) "|today|now|currently|at\\s+present" else "")

    private val span = rx("""(?:between|from)\s+(?:$t1)\s+(?:and|to)\s+(?:$t2)|between\s+the\s+two\s+\p{L}+|(?:over|in|during|within)\s+(?:that|this|the)\s+(?:time|period|interval|meantime|span)|in\s+between""")
    private val table: List<Pair<Mark, Regex>> = listOf(
        Mark.EQUAL to rx("""equall?ed|equals|matched|(?:was|were|is|are)\s+equal\s+to|(?:was|were|is|are)\s+the\s+same\s+as"""),
        Mark.SAME to rx("""(?:just\s+|exactly\s+)?as\s+many|the\s+same\s+number(?:\s+of)?"""),
        Mark.NET to rx("""(?:(?:there|it)\s+(?:was|is)\s+)?(?:a\s+|the\s+)?net\s+(?:increase|gain|rise|growth)(?:\s+(?:of|was|is))?"""), Mark.DOWN to rx("""(?:(?:there|it)\s+(?:was|is)\s+)?(?:a\s+|the\s+)?net\s+(?:decrease|fall|drop|loss|decline)(?:\s+(?:of|was|is))?"""),
        Mark.UP to rx("""(?:the\s+)?(?:number|total|count|figure)\b(?=.*\b(?:rose|increased|grew|climbed|went\s+up)\s+by\b)"""), Mark.DOWN to rx("""(?:the\s+)?(?:number|total|count|figure)\b(?=.*\b(?:fell|dropped|decreased|declined|went\s+down)\s+by\b)"""),
        Mark.REST to rx("""(?:rose|increased|grew|climbed|went\s+up|fell|dropped|decreased|declined|went\s+down)\s+by|(?:the\s+)?number(?=\s+(?:of|who|that)\b)"""),
        Mark.CHANGE to rx("""(?:$have|(?:$forms))\s+(?:only\s+|just\s+)?one(?:\s+(?:$things))?\s+(?:but|and)\s+not\s+the\s+other|changed\s+whether\s+they\s+(?:$have)|(?:changed|switched)\s+(?:(?:their|its|his|her)\s+)?(?:(?:(?:$full|$forms)\s+)?(?:status|results?|outcomes?)${if (head.length >= 6) "|" + q(head.removeSuffix("ed")) + "\\p{L}+" else ""})|(?:changed|switched)\s+between\s+(?:being\s+)?(?:$have|$forms)\s+and\s+(?:$lacks|not(?:\s+(?:$forms))?)|changed\s+their\s+(?:$full|${objects.lastOrNull()?.let { q(it.removeSuffix("s")) + "s?" } ?: "(?!)"})\s+status"""),
        Mark.KEPT to rx("""(?:kept|continued|continued\s+to)\s+(?:$own)|(?:remained|stayed)\s+(?:$have)${if (possessed) "|(?:kept|retained)\\s+(?:$obj|it)" else ""}"""),
        Mark.START to rx(listOfNotNull(if (ability) """(?:newly\s+)?(?:learned|learnt|began|started)\s+(?:how\s+)?(?:to\s+)?(?:$own)""" else null, relative?.start?.ifBlank { null }?.let { """(?:$it)\s+(?:$obj)""" }, """(?:started|began|begun|start|starting|begin|beginning)\s+(?:to\s+)?(?:being\s+)?(?:$have)""", if (p.state) """(?:became|become|becoming|newly)\s+(?:newly\s+)?(?:$have)""" else null,
            if (possessed) """(?:gained|gain|got|obtained|acquired|won|earned|received${relative?.gain?.ifBlank { null }?.let { "|$it" }.orEmpty()})\s+(?:$obj|it|one)|(?:were|was)\s+new\s+(?:$holders)""" else null, if (joined) """joined\s+(?:$obj|it)""" else null, if (prepositional && head == "on") """(?:went|came)\s+on(?:to)?\s+(?:$obj|it)""" else null).joinToString("|")),
        Mark.STOP to rx(listOfNotNull(if (ability) """(?:lost|lose)\s+(?:the|their|that)\s+(?:skill|ability)(?:\s+(?:to|of)\s+(?:$own))?|forgot\s+how\s+to\s+(?:$own)""" else null, relative?.stop?.ifBlank { null }?.let { """(?:$it)(?:\s+(?:$obj))?""" }, relative?.loss?.ifBlank { null }, """gave\s+(?:it|$obj)\s+up|gave\s+up\s+(?:$obj|$own)""", """(?:stopped|ceased|quit|stop|stopping)\s+(?:being\s+|to\s+be\s+)?(?:$have)|no\s+longer\s+(?:$have)""",
            if (possessed) """(?:lost|lose|losing|surrendered)\s+(?:$obj|it|one)""" else null, if (joined) """(?:left|quit)\s+(?:$obj|it)""" else null, if (prepositional && head == "on") """(?:came|went)\s+off\s+(?:$obj|it)""" else null).joinToString("|")),
        Mark.NEVER to rx("""never\s+$again(?:$have)"""),
        Mark.NEW to rx("""for\s+the\s+first\s+time"""),
        Mark.LACK to rx("""(?:(?:did|do|does|had|were|was)\s*(?:not|n't)\s+(?:been\s+)?(?:$have)|$lacks)"""),
        Mark.STAYED to rx("""(?:and\s+)?still\s+(?:do|did|does|are|were|was|is|have|had|has)(?:\s+so)?(?!\s+\p{L}+ed\b)"""),
        Mark.BOTH to rx("""(?:(?:on|in|at)\s+)?both\s+(?:$t1)\s+and\s+(?:$t2)|(?:(?:on|in|at)\s+)?both(?:\s+(?:the\s+)?(?:$things))?(?!\s+(?:on|in|at|before|the)\b)|(?:$t1)\s+and\s+(?:also\s+|again\s+)?(?:$t2)|twice|each\s+time|every\s+time|throughout|all\s+along|the\s+whole\s+time"""),
        Mark.NEITHER to rx("""(?:(?:on|in|at)\s+)?neither\s+(?:$t1)\s+nor\s+(?:$t2)|(?:(?:on|in|at)\s+)?neither(?:\s+(?:of\s+the\s+)?(?:$things))?"""), Mark.EITHER to rx("""(?:(?:on|in|at)\s+)?either(?:\s+(?:of\s+the\s+)?(?:$things))?"""),
        Mark.ONLY1 to rx("""only\s+(?:$t1)|(?:$t1)\s+only"""), Mark.ONLY2 to rx("""only\s+(?:$t2)|(?:$t2)\s+only"""),
        Mark.THAN to rx("""than|as(?=\s+(?:$t1|$t2))"""), Mark.SINCE to rx(if (around) "(?!)" else """(?:after|since)\s+(?:$t1)"""), Mark.T1 to rx(t1), Mark.T2 to rx(t2), Mark.HAVE to rx(have), Mark.STILL to rx("still"), Mark.NOT to rx("(?:but\\s+)?not"), Mark.MORE to rx("more|extra|additional"), Mark.FEWER to rx("fewer|less"))
    private val bareStart = rx("started|began"); private val bareStop = rx("stopped|ceased")

    private val singular = p.people.lowercase().split(' ').filter { it.isNotEmpty() }.flatMap { listOf(it, singular(it), if (it.endsWith("s") || it == p.people.lowercase().split(' ').last()) it else it + "s") }.distinct()
    private val who = singular.joinToString("|") { q(it) } + "|" + GROUPS
    /** The words that may stand between the parts without meaning anything of their own. “Them”, “the same” and “again” do mean something, so they are not here. */
    private val small = rx("""(?:even|of|the|a|an|who|that|had|have|has|were|was|are|is|be|been|being|did|do|there|those(?=\s+(?:who|that)(?!\p{L}))|$who)""")
    private val also = rx("also|then|as\\s+well")
    /** “Attended both workshops”, “the spring workshop”: the object stands with the time, so the verb may do without it. */
    private val apart = if (objects.isEmpty() || prepositional || p.state) null else rx("""(?:both|either|neither|one|(?:the\s+)?(?:$t1|$t2))\s+(?:of\s+the\s+)?(?:${q(objects.last().removeSuffix("s"))}s?)|(?:$t1|$t2)(?<=${q(objects.last())})""") to rx(forms)

    private val none = rx("""(?:no|not\s+one|not\s+a\s+single|not\s+any)(?:\s+(?:of\s+the\s+)?(?:$who))|nobody|no\s+one|no-one|none(?:\s+of\s+the)?""")
    private val every = rx("""all|every|everyone|everybody|each""")
    private val fraction = rx("""(a|one|two|three)\s+(third|quarter|fifth|tenth)s?""")
    private val half = rx("""(?:(more\s+than|over|at\s+least|exactly|fewer\s+than|less\s+than|under|no\s+more\s+than|at\s+most|just|only)\s+)?half|(most|(?:a|the)\s+majority)|(a\s+minority)""")
    private val how = Regex("""(?<![\p{L}\p{N}])(exactly|precisely|only|just|at least|no fewer than|not fewer than|no less than|at most|no more than|not more than|up to|more than|over|fewer than|less than|under)\s+$""", RegexOption.IGNORE_CASE)
    private val vague = rx("""about|around|roughly|nearly|almost|some|several|many|few|approximately""")

    /** The sentence without the “could” that belongs to the result itself. */
    fun unhedged(t: String) = if (ability) rx("$have|$lacks").replace(t, " ") else t
    /** Whether the sentence has anything to do with these people and how many there were. */
    fun speaksOf(t: String) = (wholes(t).isNotEmpty() || none.containsMatchIn(t) || every.containsMatchIn(t) || half.containsMatchIn(t) || fraction.containsMatchIn(t) || vague.containsMatchIn(t) || rx("more|fewer|most|as\\s+many").containsMatchIn(t) || Regex("%|\\bper ?cent", RegexOption.IGNORE_CASE).containsMatchIn(t)) && (rx(who).containsMatchIn(t) || moves(t) || rx("$have|$lacks").containsMatchIn(t))
    /** Whether it speaks of anyone changing or staying the same, and not just of one of the totals. */
    fun moves(t: String) = table.filter { it.first in setOf(Mark.START, Mark.STOP, Mark.KEPT, Mark.STILL, Mark.CHANGE, Mark.NEVER, Mark.NEW, Mark.BOTH, Mark.NEITHER, Mark.UP, Mark.DOWN, Mark.NET) }.any { it.second.containsMatchIn(t) } || bareStart.containsMatchIn(t) || bareStop.containsMatchIn(t)

    /** One claim that takes up the whole of [from] until [to], or nothing. */
    fun read(t: String, from: Int, to: Int, elliptic: Boolean = false): Claim? {
        if (to <= from) return null
        val text = StringBuilder(t.substring(0, to)); for (i in 0 until from) text[i] = ' '
        fun hide(r: IntRange) { for (i in r) text[i] = ' ' }
        for (m in span.findAll(text.toString()).toList()) hide(m.range)
        if (Regex("""\bfrom\b[^.]*\bto\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) return null

        val atoms = mutableListOf<Atom>()
        // An amount is looked for first, so that “no more than” is never taken for “no” or for “more”.
        val amount = amount(text.toString(), from) { hide(it) }
        for ((mark, r) in table) for (m in r.findAll(text.toString()).toList()) { atoms += Atom(mark, m.range, mark == Mark.LACK && Regex("not|n't", RegexOption.IGNORE_CASE).containsMatchIn(m.value), Regex("\\b(?:not|no|without|unable|cannot)\\b|n't", RegexOption.IGNORE_CASE).containsMatchIn(m.value), Regex("\\b(?:it|them|one)$", RegexOption.IGNORE_CASE).containsMatchIn(m.value)); hide(m.range) }
        if ((elliptic || atoms.any { it.mark == Mark.EQUAL || it.mark == Mark.SAME }) && bareStop.containsMatchIn(text) || elliptic && atoms.none { it.mark in setOf(Mark.START, Mark.STOP, Mark.HAVE, Mark.LACK, Mark.KEPT, Mark.NEVER) }) { bareStart.find(text)?.let { atoms += Atom(Mark.START, it.range); hide(it.range) } ?: bareStop.find(text)?.let { atoms += Atom(Mark.STOP, it.range); hide(it.range) } }
        if (apart != null && atoms.none { it.mark in setOf(Mark.HAVE, Mark.LACK, Mark.START, Mark.STOP, Mark.KEPT, Mark.NEVER, Mark.CHANGE) } && apart.first.containsMatchIn(t.substring(from, to))) apart.second.find(text)?.let { atoms += Atom(Mark.HAVE, it.range); hide(it.range) }
        // “The same fifteen did it both times” says no more than “fifteen did”. Anywhere else “the same” points at someone.
        if (atoms.any { it.mark == Mark.BOTH }) rx("same").find(text)?.let { hide(it.range) }
        // A second number may only say how many there were to begin with.
        val among = Regex("""(?<![\p{L}\p{N}])(?:out\s+)?of\s+(?:all\s+)?(?:(?:the|these|those|our)\s+)?(?:same\s+)?$""", RegexOption.IGNORE_CASE); var outOf: Long? = null
        for (n in wholes(text.toString())) { val before = text.substring(0, n.range.first); val lead = among.find(before)
            if (outOf != null || lead == null && !((amount?.kind == Amount.Kind.ALL || amount?.kind == Amount.Kind.NOT_ALL) && before.isBlank())) return null
            outOf = n.value; hide((lead?.range?.first ?: n.range.first)..n.range.last) }
        for (m in small.findAll(text.toString()).toList()) hide(m.range)
        // In a second claim “10 then failed” may be 10 of the ones just named, so there it is not passed over.
        if (!elliptic) for (m in also.findAll(text.toString()).toList()) hide(m.range)
        if (text.any { it.isLetterOrDigit() || it == '%' || it == '(' || it == '[' }) return null
        // “Ten lost it”: lost what? Another part of the sentence has to have said it.
        if (!elliptic) atoms.sortedBy { it.range.first }.firstOrNull { it.mark in setOf(Mark.HAVE, Mark.LACK, Mark.START, Mark.STOP, Mark.KEPT, Mark.NEVER) }?.let { if (it.pointing) return null }
        return claim(t, atoms.sortedBy { it.range.first }, amount, outOf, from, to)
    }

    private fun amount(text: String, from: Int, hide: (IntRange) -> Unit): Amount? {
        val time = (span.findAll(text) + rx(t1).findAll(text) + rx(t2).findAll(text)).map { it.range }.toList()
        fun untimed(r: IntRange) = time.none { r.first in it }
        val numbers = wholes(text).filter { n -> untimed(n.range) && !n.year }
        none.find(text)?.let { m -> hide(m.range); return Amount(m.range, 0, Extent.EXACTLY, Amount.Kind.NONE) }
        fraction.find(text)?.let { m -> hide(m.range); val top = when (m.groupValues[1].lowercase()) { "two" -> 2L; "three" -> 3L; else -> 1L }
            return Amount(m.range, top, Extent.EXACTLY, Amount.Kind.PART, when (m.groupValues[2].lowercase()) { "third" -> 3L; "quarter" -> 4L; "fifth" -> 5L; else -> 10L }) }
        half.find(text)?.let { m ->
            val word = m.groupValues[1].lowercase().replace(Regex("\\s+"), " "); hide(m.range)
            val kind = if (m.groupValues[2].isNotEmpty()) Amount.Kind.OVER_HALF else if (m.groupValues[3].isNotEmpty()) Amount.Kind.UNDER_HALF else when (word) { "more than", "over" -> Amount.Kind.OVER_HALF; "fewer than", "less than", "under" -> Amount.Kind.UNDER_HALF; "at least" -> Amount.Kind.HALF_OR_MORE; "no more than", "at most" -> Amount.Kind.HALF_OR_LESS; else -> Amount.Kind.HALF }
            return Amount(m.range, null, Extent.EXACTLY, kind) }
        val first = numbers.firstOrNull { n -> !Regex("""\b(?:of|all)\s+(?:(?:the|these|those|our)\s+)?(?:same\s+)?$""", RegexOption.IGNORE_CASE).containsMatchIn(text.substring(0, n.range.first)) }
        if (first == null) { val m = rx("not\\s+(?:all|every|everyone|everybody|each)").find(text) ?: every.find(text) ?: return null; hide(m.range); return Amount(m.range, null, Extent.EXACTLY, if (m.value.startsWith("not", true)) Amount.Kind.NOT_ALL else Amount.Kind.ALL) }
        // “Between 10 and 20” is two limits. “Ten or more” is one.
        val second = numbers.getOrNull(numbers.indexOf(first) + 1)
        Regex("""(?<!\p{L})between\s+$""", RegexOption.IGNORE_CASE).find(text.substring(0, first.range.first))?.let { m ->
            if (second == null || text.substring(first.range.last + 1, second.range.first).trim().lowercase() != "and" || second.value < first.value) return null
            val r = m.range.first..second.range.last; hide(r); return Amount(r, first.value, Extent.AT_LEAST, Amount.Kind.COUNT, second.value) }
        Regex("""^\s+or\s+(more|fewer|less)\b""", RegexOption.IGNORE_CASE).find(text.substring(first.range.last + 1))?.let { m ->
            if (how.containsMatchIn(text.substring(0, first.range.first))) return null
            val r = first.range.first..first.range.last + 1 + m.range.last; hide(r); return Amount(r, first.value, if (m.groupValues[1].equals("more", true)) Extent.AT_LEAST else Extent.AT_MOST, Amount.Kind.COUNT) }
        val said = how.find(text.substring(0, first.range.first)); val r = (said?.range?.first ?: first.range.first)..first.range.last
        val extent = when (said?.groupValues?.get(1)?.lowercase()) { null, "exactly", "precisely", "only", "just" -> Extent.EXACTLY; "at least", "no fewer than", "not fewer than", "no less than" -> Extent.AT_LEAST; "at most", "no more than", "not more than", "up to" -> Extent.AT_MOST; "more than", "over" -> Extent.MORE_THAN; else -> Extent.FEWER_THAN }
        hide(r); return Amount(r, first.value, extent, Amount.Kind.COUNT)
    }

    /** Puts the parts together. Any combination that could be taken two ways gives nothing. */
    private fun claim(t: String, all: List<Atom>, amount: Amount?, outOf: Long?, from: Int, to: Int): Claim? {
        // “Since 2019” is the later time for a change, and a stretch of time for anything else.
        val moved = all.any { it.mark == Mark.START || it.mark == Mark.STOP }; if (!moved && all.any { it.mark == Mark.SINCE }) return null
        val atoms = all.filter { it.mark != Mark.REST }.map { if (it.mark == Mark.SINCE) Atom(Mark.T2, it.range) else it }
        fun has(m: Mark) = atoms.any { it.mark == m }
        fun n(m: Mark) = atoms.count { it.mark == m }
        val start = from + t.substring(from, to).indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        // What stands before the number and limits it belongs to the claim: “Of those who failed the first, 10 passed the second”.
        val limited = atoms.any { it.mark != Mark.T1 && it.mark != Mark.T2 && it.mark != Mark.REST && it.range.first < (amount?.range?.first ?: 0) }
        fun made(q: Quantity, e: Extent, v: Long, whole: Boolean = false) = Claim(q, e, v, (if (whole || limited) start else minOf(amount?.range?.first ?: start, atoms.firstOrNull()?.range?.first?.takeIf { amount == null } ?: Int.MAX_VALUE))..(t.substring(0, to).trimEnd().length - 1))

        // The two totals set against each other.
        val equal = has(Mark.SAME) || has(Mark.EQUAL)
        if (equal) { val rest = atoms.filter { it.mark !in setOf(Mark.SAME, Mark.EQUAL, Mark.THAN) }.map { it.mark }.sorted(); if (amount != null || outOf != null) return null
            return if (rest == listOf(Mark.START, Mark.STOP) || rest == listOf(Mark.T1, Mark.T2, Mark.HAVE) && has(Mark.SAME)) made(Quantity.NET, Extent.EXACTLY, 0, true) else null }
        if (has(Mark.UP) || has(Mark.DOWN) || has(Mark.NET) || (has(Mark.MORE) || has(Mark.FEWER))) {
            // “Fewer held one in 2021 than in 2022”: no number, but a direction.
            if (amount == null && outOf == null && has(Mark.THAN) && atoms.map { it.mark }.sorted().let { it == listOf(Mark.T1, Mark.T2, Mark.HAVE, Mark.MORE, Mark.THAN) || it == listOf(Mark.T1, Mark.T2, Mark.HAVE, Mark.FEWER, Mark.THAN) }) {
                val later = atoms.first { it.mark == Mark.T1 || it.mark == Mark.T2 }.mark == Mark.T2; return made(Quantity.NET, if (has(Mark.MORE) == later) Extent.MORE_THAN else Extent.FEWER_THAN, 0, true) }
            if (amount?.kind != Amount.Kind.COUNT || amount.most != null || outOf != null && outOf != p.total) return null; val number = amount.number!!
            val marks = atoms.map { it.mark }
            val sign: Int = when {
                has(Mark.UP) || has(Mark.DOWN) || has(Mark.NET) -> { if (marks.any { it !in setOf(Mark.UP, Mark.DOWN, Mark.NET, Mark.HAVE) } || n(Mark.HAVE) > 1 || (has(Mark.UP) || has(Mark.DOWN) && rx("number|total|count|figure").containsMatchIn(t.substring(from, to))) && !has(Mark.HAVE)) return null; if (has(Mark.DOWN)) -1 else 1 }
                else -> { if (has(Mark.MORE) && has(Mark.FEWER) || n(Mark.HAVE) != 1 || marks.any { it !in setOf(Mark.MORE, Mark.FEWER, Mark.HAVE, Mark.T1, Mark.T2, Mark.THAN) }) return null
                    val than = atoms.firstOrNull { it.mark == Mark.THAN }?.range?.first ?: Int.MAX_VALUE; val main = atoms.filter { it.mark in setOf(Mark.T1, Mark.T2) && it.range.first < than }; val other = atoms.filter { it.mark in setOf(Mark.T1, Mark.T2) && it.range.first > than }
                    if (main.size > 1 || other.size > 1 || main.isEmpty() && other.isEmpty() || main.isNotEmpty() && other.isNotEmpty() && main[0].mark == other[0].mark) return null
                    val later = main.firstOrNull()?.let { it.mark == Mark.T2 } ?: (other.single().mark == Mark.T1); if (has(Mark.MORE) == later) 1 else -1 }
            }
            // “Fell by at least 4” is a net change of minus four or lower.
            val e = if (sign > 0) amount.extent else when (amount.extent) { Extent.AT_LEAST -> Extent.AT_MOST; Extent.AT_MOST -> Extent.AT_LEAST; Extent.MORE_THAN -> Extent.FEWER_THAN; Extent.FEWER_THAN -> Extent.MORE_THAN; else -> Extent.EXACTLY }
            // “At most” says nothing about a change in the other direction, so it is left alone.
            if (amount.extent == Extent.AT_MOST || amount.extent == Extent.FEWER_THAN) return null
            return made(Quantity.NET, e, sign * number, !(has(Mark.MORE) || has(Mark.FEWER)))
        }
        if (amount == null || has(Mark.THAN)) return null
        // The amount is of people, so it stands before what they did: not “started passing at ten”, nor “after ten students left”.
        val last = atoms.filter { it.mark !in setOf(Mark.T1, Mark.T2, Mark.BOTH, Mark.EITHER, Mark.NEITHER, Mark.ONLY1, Mark.ONLY2, Mark.NEW, Mark.NOT) }.maxOfOrNull { it.range.first } ?: return null
        if (amount.range.last > last || Regex("""\b(?:at|after|by|for|on|to|in|until|since|aged|before|than)\s+$""", RegexOption.IGNORE_CASE).containsMatchIn(t.substring(0, amount.range.first))) return null

        // One state at one time is one of the two totals, and a total can be given back wrong.
        atoms.filter { it.mark != Mark.T1 && it.mark != Mark.T2 }.singleOrNull()?.takeIf { (it.mark == Mark.HAVE || it.mark == Mark.LACK) && atoms.size == 2 }?.let { s ->
            if (outOf != null && outOf != p.total) return null; val n = p.total; val q = if (atoms.any { it.mark == Mark.T1 }) Quantity.FIRST else Quantity.SECOND
            val (e, v) = when (amount.kind) { Amount.Kind.NONE -> Extent.EXACTLY to 0L; Amount.Kind.COUNT -> if (amount.most != null) return null else amount.extent to amount.number!!; Amount.Kind.ALL -> Extent.EXACTLY to n; Amount.Kind.NOT_ALL -> Extent.FEWER_THAN to n
                Amount.Kind.HALF -> if (n % 2 == 0L) Extent.EXACTLY to n / 2 else return null; Amount.Kind.PART -> if (n * amount.number!! % amount.most!! == 0L) Extent.EXACTLY to n * amount.number / amount.most else return null
                Amount.Kind.OVER_HALF -> Extent.MORE_THAN to n / 2; Amount.Kind.UNDER_HALF -> Extent.FEWER_THAN to (n + 1) / 2; Amount.Kind.HALF_OR_MORE -> Extent.AT_LEAST to (n + 1) / 2; Amount.Kind.HALF_OR_LESS -> Extent.AT_MOST to n / 2 }
            if (s.mark == Mark.HAVE) return made(q, e, v)
            return made(q, when (e) { Extent.AT_LEAST -> Extent.AT_MOST; Extent.AT_MOST -> Extent.AT_LEAST; Extent.MORE_THAN -> Extent.FEWER_THAN; Extent.FEWER_THAN -> Extent.MORE_THAN; else -> e }, n - v) }
        if (amount.kind == Amount.Kind.NONE && (has(Mark.EITHER) || has(Mark.NEITHER) || has(Mark.NEVER))) return null
        val cell = cell(atoms) ?: return null; val (h1, h2, given) = cell
        val q = if (h1 == null) Quantity.CHANGED else quantity(h1, h2!!)
        // Out of whom: everyone, or the ones the sentence starts from.
        val whole = when (given) { 1 -> if (h1!!) p.before else p.total - p.before; 2 -> if (h2!!) p.after else p.total - p.after; else -> p.total }
        if (outOf != null && outOf != whole && outOf != p.total) return null
        return when (amount.kind) {
            Amount.Kind.NONE -> made(q, Extent.EXACTLY, 0); Amount.Kind.COUNT -> made(q, amount.extent, amount.number!!).let { c -> if (amount.most == null) c else c.copy(also = c.copy(extent = Extent.AT_MOST, number = amount.most)) }
            // “Everyone who had it first had it second”: nobody is in the one place that would make it false.
            Amount.Kind.ALL -> when (given) { 1 -> made(quantity(h1!!, !h2!!), Extent.EXACTLY, 0); 2 -> made(quantity(!h1!!, h2!!), Extent.EXACTLY, 0); else -> made(q, Extent.EXACTLY, whole) }
            Amount.Kind.NOT_ALL -> when (given) { 1 -> made(quantity(h1!!, !h2!!), Extent.AT_LEAST, 1); 2 -> made(quantity(!h1!!, h2!!), Extent.AT_LEAST, 1); else -> made(q, Extent.FEWER_THAN, whole) }
            Amount.Kind.PART -> if (whole * amount.number!! % amount.most!! == 0L) made(q, Extent.EXACTLY, whole * amount.number / amount.most) else null
            Amount.Kind.HALF -> if (whole % 2 == 0L) made(q, Extent.EXACTLY, whole / 2) else null
            Amount.Kind.OVER_HALF -> made(q, Extent.MORE_THAN, whole / 2); Amount.Kind.UNDER_HALF -> made(q, Extent.FEWER_THAN, (whole + 1) / 2)
            Amount.Kind.HALF_OR_MORE -> made(q, Extent.AT_LEAST, (whole + 1) / 2); Amount.Kind.HALF_OR_LESS -> made(q, Extent.AT_MOST, whole / 2)
        }
    }

    private fun quantity(h1: Boolean, h2: Boolean) = if (h1 && h2) Quantity.BOTH else if (h2) Quantity.STARTED else if (h1) Quantity.STOPPED else Quantity.NEITHER

    /** Who is meant: had it the first time, had it the second time, and which of the two the sentence starts from (0 for neither). Both null stands for “changed”. */
    private fun cell(atoms: List<Atom>): Triple<Boolean?, Boolean?, Int>? {
        val times = atoms.filter { it.mark == Mark.T1 || it.mark == Mark.T2 }; val states = atoms.filter { it.mark == Mark.HAVE || it.mark == Mark.LACK }
        // “Still” with the same state named twice adds nothing; with one state it says that it was so before too.
        val twice = states.size == 2 && states[0].mark == states[1].mark
        val others = atoms - times.toSet() - states.toSet() - (if (twice) atoms.filter { it.mark == Mark.STILL } else emptyList()).toSet(); fun only(vararg m: Mark) = others.map { it.mark }.sorted() == m.sorted()
        fun first(t: Atom) = t.mark == Mark.T1
        if (only(Mark.CHANGE)) return if (states.isEmpty() && (times.isEmpty() || times.size == 2)) Triple(null, null, 0) else null
        if (only(Mark.START) || only(Mark.STOP)) {
            val up = others[0].mark == Mark.START; val result = !up to up
            if (states.isEmpty()) return if (times.isEmpty() || times.size == 1 && !first(times[0])) Triple(result.first, result.second, 0) else null
            // “Of those employed in 2019, twelve lost their job”: the state named has to be the one the change starts from or ends in.
            val s = states.singleOrNull() ?: return null; val near = attach(states + others, times)?.get(s) ?: return null; val had = s.mark == Mark.HAVE
            if (times.size > 1 && first(times[0]) == first(times[1]) || times.size > 2) return null
            return if (first(near) && had == result.first) Triple(result.first, result.second, 1) else if (!first(near) && had == result.second) Triple(result.first, result.second, 2) else null
        }
        if (only(Mark.KEPT) && states.size == 1) return if (states[0].mark == Mark.HAVE && times.size in 1..2 && first(times[0]) && (times.size == 1 || !first(times[1]))) Triple(true, true, 1) else null
        if (only(Mark.KEPT)) return if (states.isEmpty() && times.isEmpty()) Triple(true, true, 0) else null
        if (only(Mark.STILL)) return if (states.size == 1 && (times.isEmpty() || times.size == 1 && !first(times[0]))) states[0].let { s -> if (s.mark == Mark.HAVE) Triple(true, true, 0) else if (s.plain) Triple(false, false, 0) else null } else null
        if (only(Mark.STAYED)) return if (states.size == 1 && states[0].mark == Mark.HAVE && times.isNotEmpty() && times.size <= 2 && first(times[0]) && (times.size == 1 || !first(times[1]))) Triple(true, true, 0) else null
        if (only(Mark.NEVER) || only(Mark.NEVER, Mark.EITHER)) return if (states.isEmpty() && times.isEmpty()) Triple(false, false, 0) else null
        if (only(Mark.KEPT, Mark.BOTH)) return if (states.isEmpty() && times.isEmpty()) Triple(true, true, 0) else null
        // “For the first time” may reach back before either count, so it is left open.
        if (others.any { it.mark == Mark.NEW }) return null
        if (only(Mark.BOTH)) return if (states.size == 1 && times.isEmpty()) states[0].let { s -> if (s.mark == Mark.HAVE) Triple(true, true, 0) else if (s.plain) Triple(false, false, 0) else null } else null
        if (only(Mark.NEITHER)) return if (states.size == 1 && times.isEmpty() && states[0].mark == Mark.HAVE) Triple(false, false, 0) else null
        if (only(Mark.EITHER)) return if (states.size == 1 && times.isEmpty() && states[0].mark == Mark.LACK && states[0].negated) Triple(false, false, 0) else null
        if (only(Mark.ONLY1) || only(Mark.ONLY2)) return if (states.size == 1 && times.isEmpty() && states[0].mark == Mark.HAVE) (others[0].mark == Mark.ONLY1).let { Triple(it, !it, 0) } else null
        if (only(Mark.NOT)) { // “passed the first test but not the second”
            val s = states.singleOrNull()?.takeIf { it.mark == Mark.HAVE } ?: return null; if (times.size != 2 || first(times[0]) == first(times[1])) return null
            val no = others[0].range.first; return if (s.range.first < times[0].range.first && no in times[0].range.last..times[1].range.first) first(times[0]).let { Triple(it, !it, 0) } else null }
        if (others.isEmpty() && states.size == 2 && times.size == 2 && first(times[0]) != first(times[1])) {
            val at = attach(states, times) ?: return null; val a = states[0]; val b = states[1]; val one = first(at.getValue(a)); if (one == first(at.getValue(b))) return null
            val x = a.mark == Mark.HAVE; val y = b.mark == Mark.HAVE; return if (one) Triple(x, y, 1) else Triple(y, x, 2) }
        return null
    }
    /** “Did not pass both” may mean one of them; “failed both” cannot. */
    private val Atom.plain get() = !loose

    /** Which time goes with which state: the one that follows it before the next state, or the one right before it. */
    private fun attach(states: List<Atom>, times: List<Atom>): Map<Atom, Atom>? {
        val line = (states + times).sortedBy { it.range.first }; val out = HashMap<Atom, Atom>(); val free = times.toMutableList()
        for ((i, s) in line.withIndex()) if (s in states) { val next = line.getOrNull(i + 1)?.takeIf { it in free }; if (next != null) { out[s] = next; free -= next } else line.getOrNull(i - 1)?.takeIf { it in free }?.let { out[s] = it; free -= it } }
        return out
    }
}
