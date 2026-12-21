package folio.research

/*
 * What else fits. The same people were counted twice, and only the two totals are known. How many changed is then not
 * known, only bounded, and every answer here is worked out from those bounds in a fixed number of steps. Nothing is
 * sampled, nobody is listed one by one, and no possible history is called more or less likely than another.
 */

/** What must be true of the two counts before anything can be worked out from them. A person says so; Folio does not assume it. */
enum class Condition(val words: String, val refusal: String) {
    MATCHED("same people", "These must be the same people both times. Two different groups cannot show who changed."),
    MEANING("same meaning", "What was counted must mean the same both times. Otherwise a change in the rule looks like a change in people."),
    COMPLETE("nobody missing", "Everyone must be counted both times. Someone missing from one count could belong in any row.")
}

/** The four rows every person falls into, and two sums of them. */
enum class Quantity { BOTH, STARTED, STOPPED, NEITHER, CHANGED, NET, FIRST, SECOND }

/** One possible history, as counts. It is never a list of particular people. */
data class History(val both: Long, val started: Long, val stopped: Long, val neither: Long) {
    val total get() = both + started + stopped + neither
    operator fun get(q: Quantity): Long = when (q) {
        Quantity.BOTH -> both; Quantity.STARTED -> started; Quantity.STOPPED -> stopped; Quantity.NEITHER -> neither
        Quantity.CHANGED -> started + stopped; Quantity.NET -> started - stopped; Quantity.FIRST -> both + stopped; Quantity.SECOND -> both + started
    }
}

/**
 * Two exact counts of the same people. [outcome] is the word the source uses, such as “passed” or “employed”; [state] says
 * it describes how people are and not what they did.
 */
data class Paired(val people: String, val total: Long, val outcome: String, val state: Boolean, val first: String, val before: Long,
                  val second: String, val after: Long, val held: Set<Condition> = emptySet()) {
    val net get() = after - before

    /** The history in which this many are counted both times. Only meaningful inside the bounds. */
    fun history(both: Long) = History(both, after - both, before - both, total - before - after + both)

    private val doing: String? get() = if (state) null else outcome.trim().split(' ').let { w -> gerund(w[0])?.let { (listOf(it) + w.drop(1)).joinToString(" ") } }
    /** “Became employed” reads well. “Became on temporary contracts” does not. */
    private val single get() = ' ' !in outcome.trim()
    /** What a row is called, in the source's own word. */
    fun name(q: Quantity): String {
        val said = outcome.ifBlank { "counted" }; val Said = said.replaceFirstChar(Char::uppercase)
        return when (q) {
            Quantity.BOTH -> if (state) "$Said both times" else "$Said both"
            Quantity.STARTED -> if (state) (if (single) "Became $said" else "$Said only the second time") else doing?.let { "Started $it" } ?: "$Said only the second"
            Quantity.STOPPED -> if (state) (if (single) "No longer $said" else "$Said only the first time") else doing?.let { "Stopped $it" } ?: "$Said only the first"
            Quantity.NEITHER -> if (said == "passed") "Failed both" else if (state) "$Said neither time" else "$Said neither"
            Quantity.CHANGED -> "Changed"; Quantity.NET -> "Net change"; Quantity.FIRST -> first.replaceFirstChar(Char::uppercase); Quantity.SECOND -> second.replaceFirstChar(Char::uppercase)
        }
    }
    /** “students who passed”, “people who were employed”. */
    val those get() = "${people.ifBlank { "people" }} who ${if (state) "were " else ""}${outcome.ifBlank { "were counted" }}"
    /** “first test” and “second test” are two tests; 2019 and 2024 are just two times. */
    private val kind: String? get() { val a = first.trim().substringAfterLast(' ', ""); return a.takeIf { it.length > 2 && it.all(Char::isLetter) && it == second.trim().substringAfterLast(' ', "") && !it.endsWith("s") } }
    /** “ in 2019” reads on as it is; any other name stands beside the number. */
    fun at(time: String): String = time.trim().let { t -> if (t.isEmpty()) "" else if (Regex("^(?:in|at|on|by|before|after|during|for|since)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t)) " " + t.replaceFirstChar(Char::lowercase) else " ($t)" }
    fun inWords(q: Quantity) = when (q) {
        Quantity.BOTH -> if (state) "were $outcome both times" else kind?.let { "$outcome both ${it}s" } ?: "$outcome both"
        Quantity.NEITHER -> if (outcome == "passed") kind?.let { "failed both ${it}s" } ?: "failed both" else if (state) "were $outcome neither time" else kind?.let { "$outcome neither $it" } ?: "$outcome neither"
        Quantity.CHANGED -> "changed"; Quantity.NET -> "more $outcome"; Quantity.FIRST -> "$what${at(first)}"; Quantity.SECOND -> "$what${at(second)}"
        else -> name(q).replaceFirstChar(Char::lowercase).let { if (state && !it.startsWith("became ")) "were $it" else it }
    }
}

private val irregular = mapOf("won" to "winning", "slept" to "sleeping", "ate" to "eating", "drank" to "drinking", "ran" to "running", "wrote" to "writing", "read" to "reading", "met" to "meeting", "kept" to "keeping", "left" to "leaving", "spoke" to "speaking", "drove" to "driving", "paid" to "paying", "felt" to "feeling", "took" to "taking", "sang" to "singing", "swam" to "swimming", "held" to "holding", "had" to "having", "went" to "going", "came" to "coming", "bought" to "buying", "brought" to "bringing", "built" to "building", "caught" to "catching", "chose" to "choosing", "did" to "doing", "fell" to "falling", "found" to "finding", "flew" to "flying", "got" to "getting", "gave" to "giving", "grew" to "growing", "heard" to "hearing", "knew" to "knowing", "led" to "leading", "lent" to "lending", "lost" to "losing", "made" to "making", "rode" to "riding", "said" to "saying", "saw" to "seeing", "sold" to "selling", "sent" to "sending", "sat" to "sitting", "spent" to "spending", "stood" to "standing", "taught" to "teaching", "told" to "telling", "thought" to "thinking", "understood" to "understanding", "wore" to "wearing", "bore" to "bearing", "let" to "letting", "shut" to "shutting", "cut" to "cutting", "put" to "putting", "lit" to "lighting", "laid" to "laying", "hid" to "hiding", "bit" to "biting", "sought" to "seeking", "swore" to "swearing", "threw" to "throwing", "woke" to "waking")
internal fun gerund(past: String): String? = past.lowercase().let { p ->
    irregular[p] ?: when {
        ' ' in p || p.length < 4 || !p.endsWith("ed") -> null
        p.endsWith("ied") -> p.dropLast(3) + "ying"
        p.endsWith("eed") -> p.dropLast(1) + "ing"
        else -> p.dropLast(2) + "ing"
    }
}

/** One exact row from another record about the same people. Any one of the four settles all of them. */
data class Row(val quantity: Quantity, val count: Long, val total: Long? = null, val settles: String? = null)

sealed class Fit {
    /** Every history with between [low] and [high] counted both times fits, and no other does. */
    data class Open(val paired: Paired, val low: Long, val high: Long, /** A record of who is who was used. */ val recorded: Boolean = false) : Fit() {
        val count: Long get() = high - low + 1
        val settled get() = low == high
        /** Fewest people changing. */
        val fewest get() = paired.history(high)
        /** Most people changing. */
        val most get() = paired.history(low)
        fun range(q: Quantity): LongRange = minOf(fewest[q], most[q])..maxOf(fewest[q], most[q])
    }
    /** The numbers cannot all be true. Which ones disagree is said; none is changed to make them agree. */
    data class Conflict(val why: List<String>) : Fit()
    /** Something needed has not been confirmed, or does not hold. No answer is given. */
    data class Refused(val why: List<String>) : Fit()
    /** Nobody was counted, so there is nothing to say about anyone. */
    object Nobody : Fit()
}

private const val MOST = 1_000_000_000_000_000L

/** Everything that fits the two totals and the records given. Constant work, whatever the size of the group. */
fun Paired.fit(rows: List<Row> = emptyList()): Fit {
    val missing = Condition.entries.filter { it !in held }
    if (missing.isNotEmpty()) return Fit.Refused(missing.map { it.refusal })
    if (total > MOST || before > MOST || after > MOST) return Fit.Refused(listOf("These numbers are too large to work with exactly here."))
    val who = people.ifBlank { "people" }
    val why = buildList {
        if (total < 0 || before < 0 || after < 0) add("A count cannot be below zero.")
        if (before > total) add("${grouped(before)}${at(first)} is more than the ${grouped(total)} $who there were.")
        if (after > total) add("${grouped(after)}${at(second)} is more than the ${grouped(total)} $who there were.")
    }
    if (why.isNotEmpty()) return Fit.Conflict(why)
    if (total == 0L) return Fit.Nobody
    val low = maxOf(0, before + after - total); val high = minOf(before, after)
    var known: Pair<Long, Row>? = null
    val clashes = mutableListOf<String>()
    for (r in rows) {
        if (r.count > MOST || r.count < -MOST) { clashes += "The record's number is too large to work with exactly here."; continue }
        if (r.total != null && r.total != total) { clashes += "The record is about ${grouped(r.total)} $who, not ${grouped(total)}."; continue }
        val both = when (r.quantity) {
            Quantity.BOTH -> r.count; Quantity.STARTED -> after - r.count; Quantity.STOPPED -> before - r.count; Quantity.NEITHER -> r.count - total + before + after
            Quantity.CHANGED -> (before + after - r.count).let { if (it % 2 != 0L) null else it / 2 }
            Quantity.FIRST, Quantity.SECOND -> { val is_ = if (r.quantity == Quantity.FIRST) before else after; if (r.count != is_) clashes += "The record says ${grouped(r.count)} ${inWords(r.quantity)}, and here it is ${grouped(is_)}."; continue }
            Quantity.NET -> { if (r.count != net) clashes += "The record says a net change of ${grouped(r.count)}, but the totals give ${grouped(net)}."; continue }
        }
        if (both == null || both !in low..high) { clashes += "The record says ${grouped(r.count)} ${inWords(r.quantity)}. With these totals it has to be ${bounds(r.quantity, low, high)}."; continue }
        val seen = known
        if (seen != null && seen.first != both) clashes += "Two records disagree: ${grouped(seen.second.count)} ${inWords(seen.second.quantity)}, and ${grouped(r.count)} ${inWords(r.quantity)}." else known = both to r
    }
    if (clashes.isNotEmpty()) return Fit.Conflict(clashes)
    return known?.let { Fit.Open(this, it.first, it.first, true) } ?: Fit.Open(this, low, high)
}

private fun Paired.bounds(q: Quantity, low: Long, high: Long): String {
    val a = history(low)[q]; val b = history(high)[q]; val x = minOf(a, b); val y = maxOf(a, b)
    return if (x == y) grouped(x) else if (q == Quantity.CHANGED) "an ${if (x % 2 == 0L) "even" else "odd"} number from ${grouped(x)} to ${grouped(y)}" else "between ${grouped(x)} and ${grouped(y)}"
}

// ---- A sentence about what happened, tested against every history that fits ----

enum class Extent(val words: String) { EXACTLY("exactly"), AT_LEAST("at least"), AT_MOST("at most"), MORE_THAN("more than"), FEWER_THAN("fewer than") }

/** A sentence Folio can test: how many, of which row, and what else it says has to be true with it. [span] is where it stands in the text it was read from. */
data class Claim(val quantity: Quantity, val extent: Extent, val number: Long, val span: IntRange = IntRange.EMPTY, val also: Claim? = null) {
    val all: List<Claim> get() = generateSequence(this) { it.also }.toList()
    /** What is said, whatever words said it. */
    val bare: Claim get() = copy(span = IntRange.EMPTY, also = also?.bare)
    fun holds(h: History): Boolean = all.all { it.one(h) }
    private fun one(h: History): Boolean = h[quantity].let { v -> when (extent) {
        Extent.EXACTLY -> v == number; Extent.AT_LEAST -> v >= number; Extent.AT_MOST -> v <= number; Extent.MORE_THAN -> v > number; Extent.FEWER_THAN -> v < number } }
}

enum class Standing(val title: String) {
    REQUIRED("Follows from these counts"),
    POSSIBLE("Possible, but not shown by these counts"),
    CONTRADICTED("Cannot be true with these counts"),
    INCONSISTENT("The counts disagree with each other"),
    UNSUPPORTED("Folio cannot test this")
}

/** The answer, with a history that can be put back on screen and counted: one where the sentence is true, one where it is not. */
data class Verdict(val standing: Standing, val holds: History? = null, val fails: History? = null)

private fun up(a: Long, b: Long) = -Math.floorDiv(-a, b)

/** Every fitting history is covered, by bounds and not by trying them, so “follows” and “cannot” are statements about all of them. */
fun judge(claim: Claim, fit: Fit): Verdict {
    val open = when (fit) { is Fit.Open -> fit; is Fit.Conflict -> return Verdict(Standing.INCONSISTENT); else -> return Verdict(Standing.UNSUPPORTED) }
    // Each quantity rises or falls in step with how many are counted both times: value(x) = value(low) + slope * (x - low).
    val p = open.paired; val last = open.high - open.low
    fun run(claim: Claim): LongRange { val start = p.history(open.low)[claim.quantity]
    val slope = when (claim.quantity) { Quantity.BOTH, Quantity.NEITHER -> 1L; Quantity.STARTED, Quantity.STOPPED -> -1L; Quantity.CHANGED -> -2L; Quantity.NET, Quantity.FIRST, Quantity.SECOND -> 0L }
    val n = claim.number.coerceIn(-3 * MOST, 3 * MOST)
    // The steps from the low end at which the sentence is true, as one run from..to. Every kind of sentence gives one run.
    val (least, greatest) = when (claim.extent) {
        Extent.EXACTLY -> n to n; Extent.AT_LEAST -> n to 4 * MOST; Extent.MORE_THAN -> n + 1 to 4 * MOST
        Extent.AT_MOST -> -4 * MOST to n; Extent.FEWER_THAN -> -4 * MOST to n - 1
    }
    return if (slope == 0L) { if (start in least..greatest) 0..last else LongRange.EMPTY } else {
        // The value is within start..end, so far-away limits are brought to just outside it before any arithmetic.
        val end = start + slope * last; val floor = minOf(start, end) - 1; val roof = maxOf(start, end) + 1
        val a = least.coerceIn(floor, roof); val b = greatest.coerceIn(floor, roof)
        val from = if (slope > 0) up(a - start, slope) else up(b - start, slope)
        val to = if (slope > 0) Math.floorDiv(b - start, slope) else Math.floorDiv(a - start, slope)
        maxOf(0, from)..minOf(last, to)
    } }
    // Said together, they have to be true together.
    val run = claim.all.map(::run).reduce { a, b -> maxOf(a.first, b.first)..minOf(a.last, b.last) }
    if (run.isEmpty()) return Verdict(Standing.CONTRADICTED, fails = p.history(open.low))
    if (run.first == 0L && run.last == last) return Verdict(Standing.REQUIRED, holds = p.history(open.high))
    // The plainest examples: the ends of the range where they serve.
    val yes = if (last in run) last else if (0L in run) 0L else run.first
    val no = if (0L !in run) 0L else if (last !in run) last else if (run.first > 0) run.first - 1 else run.last + 1
    return Verdict(Standing.POSSIBLE, p.history(open.low + yes), p.history(open.low + no))
}

// ---- The question worth asking next ----

/** A question, how many histories could still be left after the least helpful answer, and what asking it takes. */
data class Question(val text: String, val leaves: Long, val effort: Effort, val quantity: Quantity? = null, val least: Long? = null)
enum class Effort(val title: String) { KNOWN("You already have this"), ASK("Someone may remember a yes or no"), RECORD("Needs both results side by side") }

/**
 * What could be looked up, best first: the fewest histories left after the worst answer, then the least work. This is a
 * guarantee about the worst case and not a guess about what the answer will be.
 */
fun questions(open: Fit.Open, easyFirst: Boolean = false): List<Question> {
    val p = open.paired; if (open.settled) return emptyList()
    val who = p.people.ifBlank { "people" }
    val ask = listOf(Quantity.BOTH, Quantity.STARTED, Quantity.STOPPED, Quantity.NEITHER).map { q -> Question("How many $who ${p.inWords(q)}?", 1, Effort.RECORD, q) }
    // Cut the range in the middle: whatever the answer, at most half, rounded up, is left.
    val cut = open.low + (open.count + 1) / 2 - (if (open.count % 2 == 0L) 0 else 1); val yes = open.high - cut + 1; val no = cut - open.low
    val half = Question("Were there ${grouped(cut)} or more who ${p.inWords(Quantity.BOTH)}?", maxOf(yes, no), Effort.ASK, Quantity.BOTH, cut)
    val again = Question("What was the total again${p.at(p.second)}?", open.count, Effort.KNOWN)
    return (ask + half + again).sortedWith(if (easyFirst) compareBy<Question> { if (it.leaves == open.count) 1 else 0 }.thenBy { it.effort }.thenBy { it.leaves } else compareBy<Question> { it.leaves }.thenBy { it.effort })
}

/**
 * The same rule for a few named explanations a person wrote: [answers] says what each would lead one to find. Questions are
 * ordered by the largest group that no answer can split. One that leaves them all together is kept, and says so.
 */
fun <T> separate(explanations: List<T>, answers: Map<String, (T) -> String>): List<Triple<String, Int, List<List<T>>>> =
    answers.map { (question, expects) -> explanations.groupBy { plainer(expects(it)) }.let { g ->
        // Where nothing was said about an explanation, any answer could fit it, so it stays with every group.
        val unsaid = g[""].orEmpty(); val groups = g.filterKeys { it.isNotEmpty() }.values.map { it + unsaid }.ifEmpty { listOf(explanations) }
        Triple(question, groups.maxOf { it.size }, groups) } }.sortedBy { it.second }

// ---- Wording that survives ----

/** The most a sentence may say: true in every history that fits. [also] adds what stays open, for someone who wants it said. */
data class Wording(val sentence: String, val also: String? = null)

fun wording(open: Fit.Open, like: String = ""): Wording {
    val p = open.paired; val who = p.people.ifBlank { "people" }
    val spelled = like.isNotEmpty() && like.none(Char::isDigit)
    fun say(v: Long) = if (spelled) spell(v) else "%,d".format(java.util.Locale.ROOT, v)
    val change = when { p.net > 0 -> "rose by ${say(p.net)}"; p.net < 0 -> "fell by ${say(-p.net)}"; else -> "stayed the same" }
    if (open.settled) {
        val h = open.fewest
        fun part(n: Long, q: Quantity) = "${if (n == 0L) "no" else say(n)} ${who.let { if (n == 1L) singular(it) else it }} ${p.inWords(q).let { if (n == 1L) it.replaceFirst("were ", "was ") else it }}"
        return Wording("${part(h.started, Quantity.STARTED)} and ${if (h.stopped == 0L) "none" else say(h.stopped)} ${p.inWords(Quantity.STOPPED)}".replaceFirstChar(Char::uppercase), "The number of ${p.those} $change.".replaceFirstChar(Char::uppercase))
    }
    val r = open.range(Quantity.STARTED)
    return Wording("The number of ${p.those} $change", "Between ${say(r.first)} and ${say(r.last)} $who could have ${p.inWords(Quantity.STARTED).let { if (it.startsWith("became ")) "become " + it.removePrefix("became ") else it }}.")
}

internal fun singular(people: String) = when (people.lowercase()) { "people" -> "person"; "children" -> "child"; "men" -> "man"; "women" -> "woman"; "mice" -> "mouse"
    else -> if (people.endsWith("ies")) people.dropLast(3) + "y" else if (people.endsWith("s") && !people.endsWith("ss")) people.dropLast(1) else people }
