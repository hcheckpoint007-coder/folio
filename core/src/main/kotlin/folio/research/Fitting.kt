package folio.research

import folio.Doc

/** The four rows every history has, with the sign each one carries so that colour is never the only difference. */
val FOUR = listOf(Quantity.BOTH to "=", Quantity.STARTED to "+", Quantity.STOPPED to "−", Quantity.NEITHER to "·")

/** 4,812 and −250, the same on every device. */
fun grouped(n: Long): String = "%,d".format(java.util.Locale.ROOT, n).replace('-', '−')

/** What to look up next: the one number that settles everything, and an easier question for someone who cannot get it. */
data class Look(val ask: String, val why: String, val easier: String, val easierWhy: String)

/**
 * Two counts held still while what they leave open moves. Both apps show exactly this, so a history, a sentence and a
 * question mean the same on paper and on the desk. It answers and keeps nothing: [without] and [meant] belong to whoever is trying things.
 */
class Fitting(private val view: Evidence, val about: Counted, private val without: Set<String> = emptySet(), private val meant: Map<String, Claim> = emptyMap()) {
    val paired get() = about.paired
    val fit: Fit = view.fit(about, without)
    val open: Fit.Open? get() = fit as? Fit.Open
    val title: String get() = open.let { if (it == null) "Folio cannot say what else fits" else if (it.settled) "One history is left" else "${grouped(it.count)} histories fit the same two totals" }
    val caution: String get() = open.let { if (it == null) "" else if (it.settled) (if (it.recorded) "The record settles every row." else "No other history gives these totals.") else "The totals cannot say which one happened, or that any is more likely." }
    /** Why there is no answer. Empty when there is one. */
    val refused: List<String> get() = when (val f = fit) { is Fit.Conflict -> f.why; is Fit.Refused -> f.why; Fit.Nobody -> listOf("Nobody was counted, so there is nothing to show."); is Fit.Open -> emptyList() }
    val legend: String get() = if (paired.total <= 100) "Each dot is one of the ${grouped(paired.total)} in a possible history, not a particular person." else "The bar shows shares of the ${grouped(paired.total)}."
    /** The nearest history that fits, whatever was asked for. */
    fun history(both: Long): History? = open?.let { paired.history(both.coerceIn(it.low, it.high)) }

    fun told(h: History): String {
        val changed = "${grouped(h.started)} ${paired.inWords(Quantity.STARTED)} and ${grouped(h.stopped)} ${paired.inWords(Quantity.STOPPED)}."
        return if (open?.settled != false) changed else "Both totals still fit. $changed The net change is still ${grouped(paired.net)}."
    }

    /** What a mark says about these counts: what the person says it means, or what Folio could read for certain. */
    fun said(m: InkClaim): Claim? = meant[m.id] ?: (m.said as? Said.Testable)?.claim
    fun spoken(c: Claim) = c.all.joinToString(" and ", transform = ::part)
    private fun part(c: Claim) = if (c.quantity == Quantity.NET) "a net change of ${c.extent.words} ${grouped(c.number)}" else "${c.extent.words} ${grouped(c.number)} ${paired.inWords(c.quantity)}"
    val marks: List<InkClaim> get() = view.claims.filter { it.target.id == about.id }
    val drafts: List<Statement> get() = view.statements.filter { s -> s.counts.any { it.id == about.id } }
    fun verdict(c: Claim): Pair<Standing, String> = judge(c, fit).let { v -> v.standing to (open?.let { if (v.standing == Standing.REQUIRED) "True in every history that fits." else explain(c, v.standing, it) } ?: refused.joinToString(" ")) }

    /** Each thing that was written about these counts, to be read against one history at a time. */
    val claims: List<Pair<String, Claim>> by lazy { (marks.mapNotNull { m -> said(m)?.let { m.text.ifBlank { spoken(it) } to it } } +
        drafts.flatMap { s -> s.flags.filter { it.check == Check.COUNTS && it.evidence == about.id }.mapNotNull { f -> f.claim?.let { f.phrase to it } } }).distinctBy { it.second.bare } }
    fun standsIn(words: String, c: Claim, h: History) = "“$words” is ${if (c.holds(h)) "true" else "not true"} in this history."

    val look: Look? get() {
        val o = open?.takeIf { !it.settled } ?: return null; val all = questions(o); val half = all.first { it.effort == Effort.ASK }; val r = o.range(Quantity.BOTH)
        return Look(all.first().text, "The totals allow any number from ${grouped(r.first)} to ${grouped(r.last)}. This one number leaves a single history. Knowing any other row would do the same.",
            half.text, "Either answer leaves at most ${grouped(half.leaves)} of the ${grouped(o.count)}. Asking for the second total again would leave all of them.")
    }

    /** Sentences that say more than the counts do, with the words that would not. */
    val fixes: List<Pair<Statement, Flag>> get() = drafts.mapNotNull { s -> s.open.firstOrNull { it.check == Check.COUNTS && it.evidence == about.id }?.let { s to it } }
    val safe: Wording? get() = open?.let { wording(it, fixes.firstOrNull()?.second?.phrase.orEmpty()) }
}

/** What a page has to say about someone who is not sure yet: the line above the button that keeps two counts. */
fun Paired.outlook(): Pair<String, Boolean> = when (val f = fit()) {
    is Fit.Open -> (if (f.settled) "Only one history fits these totals." else "${grouped(f.count)} different histories fit these totals.") to false
    is Fit.Conflict -> f.why.joinToString(" ") to true
    is Fit.Refused -> "Say which of the three are true. Folio works out what fits only if all of them are." to false
    Fit.Nobody -> "Nobody was counted." to false
}

/** Two accounts a person imagined and the question that would tell them apart, kept as an open question and as nothing more. */
fun openQuestion(about: String, project: String, local: Boolean, one: String, other: String, ask: String, ifOne: String, ifOther: String) = Doc(
    title = "Open question · ${ask.trim().take(60)}", project = project, kind = folio.Kind.NOTE, tags = listOf("question", "imagined"), localOnly = local,
    text = "About $about\n\n**Imagined, not reported**\n\n- ${one.trim()}\n- ${other.trim()}\n\n**Would tell them apart:** ${ask.trim()}\n\n- If the first: ${ifOne.trim().ifBlank { "not said" }}\n- If the second: ${ifOther.trim().ifBlank { "not said" }}\n")
/** Whether an answer would separate two accounts. Blank until there is something to judge. */
fun apart(ask: String, ifOne: String, ifOther: String): String = if (ask.isBlank() || ifOne.isBlank() && ifOther.isBlank()) "" else
    if (separate(listOf(0, 1), mapOf(ask to { i: Int -> if (i == 0) ifOne else ifOther })).single().second == 1) "The answer would tell them apart."
    else if (ifOne.isBlank() || ifOther.isBlank()) "Say what you would find in both cases. Until then any answer could fit either." else "Both would give the same answer, so it settles nothing."

/** Two counts as a person typed them. Null until the three numbers and the thing counted are there. “were employed” is a state; “passed” is something done. */
fun typedCounts(people: String, total: String, what: String, first: String, before: String, second: String, after: String, held: Set<Condition>): Paired? {
    fun n(t: String) = t.trim().replace(",", "").toLongOrNull()
    val said = what.trim(); val state = Regex("^(?:were|was)\\s+", RegexOption.IGNORE_CASE).find(said)
    return Paired(people.trim().ifBlank { "people" }, n(total) ?: return null, said.removeRange(0, state?.value?.length ?: 0).trim().ifEmpty { return null }, state != null,
        first.trim().ifBlank { "first time" }, n(before) ?: return null, second.trim().ifBlank { "second time" }, n(after) ?: return null, held)
}
val Paired.what: String get() = (if (state) "were " else "") + outcome
/** The exercise, asked without giving any of the answer away. */
fun Paired.task() = "${grouped(before)} of ${grouped(total)} $people $what${at(first)}, and ${grouped(after)}${at(second)}. Many answers are right."
/** The passage stays; it only stops settling anything. */
fun folio.Excerpt.withoutRecord() = copy(comment = comment.lines().filterNot { it.startsWith("Record · ") }.joinToString("\n"))

/** One sentence read in each way its sources allow, less the ones a person set aside. [skipped] holds “question|option”. */
class Reread(private val view: Evidence, val of: Evidenced, skipped: Set<String> = emptySet()) {
    val rule: Rule? = view.marks.firstOrNull { m -> m.rule != null && view.thread(of).any { it.id == view.current(m.target).id } }?.rule
    val readings = view.readings(of, rule)
    val kept = readings.all.filter { x -> x.picks.none { (c, o) -> key(c, o) in skipped } }
    fun key(choice: Int, option: Int) = readings.choices[choice].let { "${it.ask}|${it.options[option]}" }
    /** What is concluded, whether the project's rule passes, and which readings lead there. */
    val conclusions: List<Triple<String, Boolean?, List<String>>> get() = kept.groupBy { it.conclusion to it.holds }.map { (said, group) -> Triple(said.first, said.second, group.map { g -> g.picks.entries.joinToString(" · ") { (c, o) -> readings.choices[c].options[o] } }) }
    val fixes: List<Triple<Statement, Flag, String>> get() = readings.copy(all = kept).let { scope -> view.statements.filter { s -> s.cites.any { c -> view.current(c).finding.key == of.finding.key } }.flatMap { s -> s.open.filter { f -> view[f.evidence]?.let { view.current(it).finding.key == of.finding.key && it.source.project == of.source.project } == true }.mapNotNull { f -> survives(s, f, scope)?.let { Triple(s, f, it) } } } }
    /** Said when there are no [fixes]. */
    val none: String get() = if (kept.mapNotNull { it.amount?.signum() }.toSet().containsAll(setOf(1, -1))) "None. These readings do not even agree which group is ahead." else "Nothing in your drafts needs to change for this."
    val left: String? get() = if (readings.left > 0) "${readings.left} more readings were not tried. Leave some choices out to cover the rest." else null
    companion object {
        const val ABOUT = "These are shares of two groups, not counts of the same people, so they cannot show who changed. Your sentence can still be read in each way its sources allow."
        const val CAUTION = "How many readings agree does not say which one is right."
    }
}
