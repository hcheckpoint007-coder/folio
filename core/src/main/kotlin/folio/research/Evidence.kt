package folio.research

import folio.Doc
import folio.Excerpt
import folio.Kind
import folio.Rect
import folio.Stroke
import folio.uid
import java.math.BigDecimal

/*
 * What the person has linked, read back from the notes themselves. Confirmed values live on the passage, a
 * mark's link on its strokes, a sentence's link in its own text. This is only a view of them: it can be thrown
 * away and built again, it changes nothing, and it runs without any model or network.
 */

/** Confirmed values with the passage and paper they came from. */
data class Evidenced(val source: Doc, val excerpt: Excerpt, val finding: Finding) {
    val id get() = excerpt.id
    val url get() = "folio://excerpt/${excerpt.id}"
    val place get() = citeLabel(source) + if (excerpt.label.isBlank()) "" else ", p. ${excerpt.label}"
    val time get() = finding.window?.words ?: "Time not stated"
}

/** Two counts of the same people, confirmed, with the passage they came from. */
data class Counted(val source: Doc, val excerpt: Excerpt, val paired: Paired) {
    val id get() = excerpt.id
    val place get() = citeLabel(source) + if (excerpt.label.isBlank()) "" else ", p. ${excerpt.label}"
}
/** One row about those people from another record. [row] names the counts it is about. */
data class Noted(val source: Doc, val excerpt: Excerpt, val row: Row) {
    val id get() = excerpt.id
    val place get() = citeLabel(source) + if (excerpt.label.isBlank()) "" else ", p. ${excerpt.label}"
}
/** Handwriting linked to two counts, with what Folio takes it to claim. */
data class InkClaim(val doc: Doc, val strokes: List<Stroke>, val text: String, val target: Counted) {
    val id get() = strokes.first().id
    val said: Said get() = readClaim(text, target.paired)
}

enum class MarkKind { NUMBER, QUESTION, RULE, MARK }

/** Handwriting the person linked to evidence. The strokes themselves are never read as a command. */
data class InkMark(val doc: Doc, val strokes: List<Stroke>, val text: String, val target: Evidenced) {
    val id get() = strokes.first().id
    val rule = Rule.of(text)
    val kind = when {
        rule != null -> MarkKind.RULE
        text.trimEnd().endsWith("?") -> MarkKind.QUESTION
        Regex("""\d""").containsMatchIn(text) -> MarkKind.NUMBER
        else -> MarkKind.MARK
    }
}

enum class Check(val title: String) {
    NUMBER("Number"), TIME("Time"), SCOPE("Who it covers"), EDITION("Newer edition"), SOURCE("Source"), COUNTS("What the counts show"), REASON("Reason")
}

/** Words in a draft that the linked evidence does not bear out as written. For the writer to judge, never a verdict. */
data class Flag(val check: Check, val start: Int, val end: Int, val phrase: String, val why: String,
                val suggestion: String? = null, val evidence: String, val kept: String? = null, /** What was read in it, so that nobody has to read the words again out of their sentence. */ val claim: Claim? = null)

/** A sentence that cites confirmed evidence. [start] and [end] index the draft's text. */
data class Statement(val doc: Doc, val start: Int, val end: Int, val text: String, val cites: List<Evidenced>, val flags: List<Flag>,
                     val counts: List<Counted> = emptyList(), /** What can be said when nothing in it is questioned. Only a sentence that was tested and holds in every history is said to follow. */ val note: String = "",
                     /** Every passage it cites, with or without numbers. */ val passages: List<String> = emptyList(),
                     /** The words of cited passages whose values nobody confirmed. */ val beside: List<String> = emptyList()) {
    val open get() = flags.filter { it.kept == null }
}

/** What a trial changes. It is held by the screen that shows it and is never written anywhere. */
data class Scenario(val without: Set<String> = emptySet(), val values: Map<String, BigDecimal> = emptyMap()) {
    val empty get() = without.isEmpty() && values.isEmpty()
}

data class Trial(val evidence: Evidenced, val finding: Finding, val before: Outcome, val after: Outcome) {
    val changed get() = before != after
}

data class MarkTrial(val mark: InkMark, val note: String, val lost: Boolean)
data class StatementTrial(val statement: Statement, val note: String, val lost: Boolean)

data class Impact(val trials: List<Trial>, val marks: List<MarkTrial>, val statements: List<StatementTrial>, val untouched: Int)

class Evidence(docs: List<Doc>, isPrivate: (Doc) -> Boolean = { it.localOnly }, forPrivate: Boolean = false) {
    private val live = docs.withoutHeld().filter { !it.deleted && (forPrivate || !isPrivate(it)) }
    val all: List<Evidenced> = live.flatMap { d -> d.excerpts.mapNotNull { e -> e.finding()?.let { Evidenced(d, e, it) } } }
    private val byId = all.associateBy { it.id }
    private val newer = all.mapNotNull { e -> e.finding.replaces?.let { it to e } }.toMap()
    val counted: List<Counted> = live.flatMap { d -> d.excerpts.mapNotNull { e -> e.paired()?.let { Counted(d, e, it) } } }
    private val countedById = counted.associateBy { it.id }
    val noted: List<Noted> = live.flatMap { d -> d.excerpts.mapNotNull { e -> e.row()?.let { Noted(d, e, it) } } }
    private val notedById = noted.associateBy { it.id }
    private val quotes: Map<String, String> = live.flatMap { d -> d.excerpts.map { it.id to it.quote } }.toMap()
    fun counts(id: String): Counted? = countedById[id] ?: notedById[id]?.row?.settles?.let { countedById[it] }
    fun records(c: Counted): List<Noted> = noted.filter { it.row.settles == c.id }
    /** Everything that fits these counts and the records about them. [without] leaves papers out, as a trial does. */
    fun fit(c: Counted, without: Set<String> = emptySet()): Fit = c.paired.fit(records(c).filter { it.source.id !in without }.map { it.row })
    private val known = docs.filter { !it.deleted }.flatMapTo(hashSetOf()) { d -> d.excerpts.map { it.id } }
    private val binned = docs.filter { it.deleted }.flatMapTo(hashSetOf()) { d -> d.excerpts.map { it.id } }

    operator fun get(id: String) = byId[id]

    /** The edition whose values now stand in for this one's, if the person accepted one. */
    fun replacement(e: Evidenced): Evidenced? = newer[e.id]

    /** What stands now for something linked earlier: the last edition accepted in its place, or itself. */
    fun current(e: Evidenced): Evidenced { var at = e; val seen = hashSetOf(e.id); while (true) { at = newer[at.id]?.takeIf { seen.add(it.id) } ?: return at } }

    /** Handwriting that says a number the evidence no longer gives. The ink keeps what was true when it was written. */
    fun outdated(m: InkMark): Boolean {
        if (m.kind != MarkKind.NUMBER || current(m.target).id == m.target.id) return false
        fun says(finding: Finding) = finding.ahead().let { f -> Regex("""\d+(?:\.\d+)?""").findAll(m.text).map { BigDecimal(it.value) }.any { n ->
            (listOf(f.first.value, f.second.value) + listOfNotNull((f.gap as? Outcome.Value)?.amount?.abs(), (relative(f.first, f.second) as? Outcome.Value)?.amount?.abs())).any { it.compareTo(n) == 0 } } }
        return says(m.target.finding) && !says(current(m.target).finding)
    }

    /**
     * Everything confirmed about the same comparison, from the shortest wait to the longest. Replaced editions are left
     * out. All of it is told the same way round, whatever order each paper names its groups in: the group that was ahead
     * in the first result comes first, so a positive gap means the same thing in every column and in a person's rule.
     */
    fun thread(e: Evidenced): List<Evidenced> = raw(e).let { list ->
        val lead = list.firstOrNull()?.finding ?: return list
        val ahead = if ((lead.gap as? Outcome.Value)?.amount?.signum() == -1) lead.second.label else lead.first.label
        list.map { if (plainer(it.finding.first.label) == plainer(ahead)) it else it.copy(finding = it.finding.turned()) }
    }
    /** One finding as it stands in its comparison. */
    fun told(e: Evidenced): Finding = thread(e).firstOrNull { it.id == e.id }?.finding ?: e.finding

    private fun raw(e: Evidenced): List<Evidenced> = all.filter {
        it.finding.key == e.finding.key && it.source.project == e.source.project && it.id !in newer
    }.sortedWith { a, b ->
        val x = a.finding.window; val y = b.finding.window
        if (x != null && y != null) x.order(y) else if (x != null) -1 else if (y != null) 1 else a.id.compareTo(b.id)
    }

    /** Passages that report one study count as one: leaving out a paper leaves out what repeats it. */
    private fun family(paper: String): Set<String> {
        val ids = all.filterTo(hashSetOf()) { it.source.id == paper }.mapTo(hashSetOf()) { it.id }
        while (true) {
            val more = all.filter { it.finding.repeats in ids || all.any { o -> o.id in ids && o.finding.repeats == it.id } }.map { it.id }
            if (!ids.addAll(more)) return ids
        }
    }

    val marks: List<InkMark> = live.flatMap { d ->
        d.strokes.filter { it.link?.startsWith("folio://excerpt/") == true }.groupBy { Triple(it.page, it.link, it.group) }.mapNotNull { (k, strokes) ->
            byId[k.second!!.substringAfterLast('/')]?.let { InkMark(d, strokes, strokes.map { s -> s.transcript }.filter { t -> t.isNotBlank() }.joinToString(" "), it) }
        }
    }

    val claims: List<InkClaim> = live.flatMap { d ->
        d.strokes.filter { it.link?.startsWith("folio://excerpt/") == true }.groupBy { Triple(it.page, it.link, it.group) }.mapNotNull { (k, strokes) ->
            counts(k.second!!.substringAfterLast('/'))?.let { InkClaim(d, strokes, strokes.map { s -> s.transcript }.filter { t -> t.isNotBlank() }.joinToString(" "), it) }
        }
    }

    val statements: List<Statement> = live.filter { it.kind != Kind.PDF && "folio://excerpt/" in it.text }.flatMap(::read)

    /** Linked passages that are gone, so a sentence cannot quietly lose its source. */
    private fun read(d: Doc): List<Statement> = blocks(d.text).mapNotNull { (range, links) ->
        val cites = links.mapNotNull { byId[it.id] }.distinctBy { it.id }
        val about = links.mapNotNull { counts(it.id) }.distinctBy { it.id }
        val text = d.text.substring(range)
        // Captions hold years and page numbers: blank them, keeping every position.
        val words = StringBuilder(text)
        for (l in links) for (i in l.start - range.first until l.end - range.first) words[i] = ' '
        val lost = links.filter { it.id !in known }.map {
            Flag(Check.SOURCE, it.start, it.end, it.caption, if (it.id in binned) "The linked passage is in the Trash." else "The linked passage is no longer in this library.", evidence = it.id, kept = d.kept()[it.id to plainer(it.caption.replace(',', ' '))])
        }
        val kept = d.kept(); val plain = words.toString()
        val said = about.map { it to readClaim(plain, it.paired) }
        val flags = lost + (if (cites.isEmpty()) emptyList() else check(plain, range.first, cites, links, kept)) +
            said.mapNotNull { (c, s) -> (s as? Said.Testable)?.let { question(it.claim, c, plain, range.first, links, kept) } } + reasons(plain, range.first, links, kept)
        if (cites.isEmpty() && about.isEmpty() && flags.isEmpty()) return@mapNotNull null
        Statement(d, range.first, range.last + 1, text, cites, flags.sortedBy { it.start }, about, note(said, plain, cites), links.map { it.id }.distinct(),
            links.map { it.id }.distinct().filter { id -> cites.none { it.id == id } }.mapNotNull { quotes[it] })
    }

    private fun note(said: List<Pair<Counted, Said>>, text: String, cites: List<Evidenced>): String {
        // Two numbers can both be right and stand beside the wrong groups. That is for the reader to see.
        val both = cites.map { current(it).finding }.any { f -> f.first.value.compareTo(f.second.value) != 0 && figures(text).map { BigDecimal(it.groupValues[1]) }.let { n -> n.any { it.compareTo(f.first.value) == 0 } && n.any { it.compareTo(f.second.value) == 0 } } }
        if (said.isEmpty()) return if (both) "Both numbers stand in what is linked. Check which group each one belongs to." else "Nothing here disagrees with what is linked."
        val tested = said.mapNotNull { (c, s) -> (s as? Said.Testable)?.takeIf { judge(it.claim, fit(c)).standing == Standing.REQUIRED } }
        val open = said.map { it.second }.firstOrNull { it == Said.Unclear || it == Said.Careful }
        return if (open != null) open.note else if (tested.isEmpty()) Said.Other.note else if (tested.any { it.rest.isNotEmpty() }) "The number follows from the counts. ${tested.first { it.rest.isNotEmpty() }.note}" else "Follows from the counts."
    }

    /** A sentence about two counts, when they do not show what it says. A link inside the words is never written over, so then nothing is suggested. */
    private fun question(claim: Claim, c: Counted, text: String, base: Int, links: List<FolioLink>, kept: Map<Pair<String, String>, String>): Flag? {
        val fit = fit(c); val verdict = judge(claim, fit)
        if (verdict.standing == Standing.REQUIRED) return null
        val phrase = text.substring(claim.span)
        val why = when (fit) { is Fit.Open -> explain(claim, verdict.standing, fit); is Fit.Conflict -> fit.why.joinToString(" "); is Fit.Refused -> fit.why.joinToString(" "); Fit.Nobody -> "Nobody was counted, so this cannot be said." }
        val better = (fit as? Fit.Open)?.takeIf { claim.all.none { c -> c.quantity == Quantity.FIRST || c.quantity == Quantity.SECOND } }?.let { wording(it, phrase).sentence }?.let { if (phrase.first().isLowerCase() || text.substring(0, claim.span.first).isNotBlank()) it.replaceFirstChar(Char::lowercase) else it }?.takeIf { it != phrase && links.none { l -> l.start <= base + claim.span.last && l.end > base + claim.span.first } }
        return Flag(Check.COUNTS, base + claim.span.first, base + claim.span.last + 1, phrase, why, better, c.id, kept[c.id to plainer(phrase.replace(',', ' '))], claim)
    }

    /** Words that give a reason, where no cited passage gives one in the same words. Asked about, never called wrong. */
    private fun reasons(text: String, base: Int, links: List<FolioLink>, kept: Map<Pair<String, String>, String>): List<Flag> {
        val cited = links.mapNotNull { l -> quotes[l.id]?.let { l.id to plainer(it) } }; if (cited.isEmpty()) return emptyList()
        // A reason someone else gave does not say why this one acted.
        // One passage has to say both: two that each hold half of it do not add up to a reason.
        val who = plainer(subject(text)); val speaks = Regex("""(?<!\p{L})${Regex.escape(who)}""")
        return reason.findAll(text).filter { m -> cited.none { (_, q) -> plainer(m.value) in q && (who.length <= 2 || speaks.containsMatchIn(q)) } }.map { m ->
            val given = cited.any { (_, q) -> plainer(m.value) in q }
            Flag(Check.REASON, base + m.range.first, base + m.range.last + 1, m.value, if (given) "The linked passage gives this reason, but not for “$who”. Who says so?" else "The linked passage does not say why in these words. Is there a record of the reason?", null, cited.first().first, kept[cited.first().first to plainer(m.value.replace(',', ' '))])
        }.toList()
    }

    private fun check(text: String, base: Int, cites: List<Evidenced>, links: List<FolioLink>, kept: Map<Pair<String, String>, String>): List<Flag> = buildList {
        fun flag(check: Check, range: IntRange, why: String, suggestion: String?, from: Evidenced) {
            val phrase = text.substring(range)
            add(Flag(check, base + range.first, base + range.last + 1, phrase, why, suggestion, from.id, kept[from.id to plainer(phrase.replace(',', ' '))]))
        }
        // A passage that is cited beside these, with no values confirmed, speaks through its own words.
        val beside = links.map { it.id }.distinct().filter { id -> cites.none { it.id == id } }.mapNotNull { quotes[it] }
        for (m in figures(text)) {
            val n = BigDecimal(m.groupValues[1])
            val points = inPoints(m)
            val current = cites.map(::current)
            fun gaps(of: List<Evidenced>) = of.mapNotNull { e -> (e.finding.gap as? Outcome.Value)?.takeIf { it.unit == "%" }?.let { e to it } }
            val fits = current.any { e ->
                val f = e.finding.ahead()
                val relative = (relative(f.first, f.second) as? Outcome.Value)?.amount
                if (points) (f.gap as? Outcome.Value)?.amount?.abs()?.compareTo(n) == 0
                else listOf(f.first, f.second).any { it.unit == "%" && it.value.compareTo(n) == 0 } ||
                    relative != null && relative.abs().setScale(n.scale(), java.math.RoundingMode.HALF_UP).compareTo(n) == 0
            }
            if (fits || beside.any { says(it, n, points) }) continue
            val asGap = gaps(current).firstOrNull { it.second.amount.abs().compareTo(n) == 0 }
            val old = cites.firstOrNull { c -> newer[c.id] != null && (gaps(listOf(c)).any { it.second.amount.abs().compareTo(n) == 0 } ||
                listOf(c.finding.first, c.finding.second).any { it.value.compareTo(n) == 0 }) }
            when {
                asGap != null -> flag(Check.NUMBER, m.range, "${asGap.first.finding.first.title} and ${asGap.first.finding.second.title} differ by " +
                    "${asGap.second.size.title}. As a relative change that is about ${(asGap.first.finding.ahead().let { relative(it.first, it.second) } as? Outcome.Value)?.let { plain(it.amount.abs()) + "%" } ?: "not defined"}.",
                    unitBefore(asGap.second.size.title, text.substring(m.range.last + 1)), asGap.first)
                old != null -> current(old).let { now ->
                    val was = listOf(old.finding.first to now.finding.first, old.finding.second to now.finding.second)
                    val direct = if (points) null else was.filter { it.first.value.compareTo(n) == 0 }.let { hits -> if (hits.size == 2 && hits[0].second.value.compareTo(hits[1].second.value) != 0) null else hits.firstOrNull() }
                    // A gap that has changed direction is no longer a matter of swapping a number.
                    val value = direct?.second?.title ?: (now.finding.gap as? Outcome.Value)?.takeIf { g -> sameWay(old.finding, now.finding) }?.size?.title
                    flag(Check.EDITION, m.range, "The edition you accepted reports ${now.finding.first.title} and ${now.finding.second.title}.", value, now)
                }
                // It stands in the passage, only not among the two values that were confirmed.
                cites.any { c -> quotes[c.id]?.let { says(it, n, points) } == true } -> {}
                else -> flag(Check.NUMBER, m.range, "The linked passage gives ${current.joinToString("; ") { "${it.finding.first.title} and ${it.finding.second.title}, ${(it.finding.gap as? Outcome.Value)?.size?.title ?: it.finding.gap.text}" }}.", null, current.first())
            }
        }
        for ((range, window) in Window.all(text)) {
            val exact = cites.any { it.finding.window?.same(window) == true }
            if (exact && !window.beyond) continue
            val near = cites.flatMap(::thread).distinctBy { it.id }
            val there = near.firstOrNull { it.finding.window?.same(window) == true }
            val longer = near.any { o -> o.finding.window?.order(window)?.let { it > 0 } == true }
            val from = there ?: cites.first()
            val why = buildString {
                if (there != null) append("At ${there.time} the difference is ${(there.finding.gap as? Outcome.Value)?.size?.title ?: there.finding.gap.text}.")
                else append("The linked result was measured at ${cites.joinToString(" and ") { it.time }}.")
                if (window.beyond && !longer) append(" Nothing longer is linked.")
            }
            flag(Check.TIME, range, why, null, from)
        }
        for (m in everyone.findAll(text)) {
            val from = cites.firstOrNull { it.finding.sample.isNotBlank() } ?: cites.first()
            flag(Check.SCOPE, m.range, if (from.finding.sample.isBlank()) "The linked passage does not say whom it studied." else "The linked evidence covers ${from.finding.sample}.", null, from)
        }
    }.sortedBy { it.start }

    /** What would change if the scenario were true. Pure: the same question always gets the same answer. */
    fun test(of: Evidenced, scenario: Scenario): Impact {
        val gone = scenario.without.flatMapTo(hashSetOf()) { family(it) }
        val names = scenario.without.mapNotNull { id -> live.firstOrNull { it.id == id }?.let(::citeLabel) }.joinToString(" and ")
        val trials = thread(of).map { e ->
            val f = e.finding.copy(first = e.finding.first.copy(value = scenario.values["${e.id}/0"] ?: e.finding.first.value),
                second = e.finding.second.copy(value = scenario.values["${e.id}/1"] ?: e.finding.second.value))
            Trial(e, f, e.finding.gap, if (e.id in gone) Outcome.Missing("Not available without $names") else f.gap)
        }
        val by = trials.associateBy { it.evidence.id }
        val moved = trials.filter { it.changed }.mapTo(hashSetOf()) { it.evidence.id }
        val hit = marks.filter { current(it.target).id in moved }.mapNotNull { m ->
            val t = by.getValue(current(m.target).id)
            when (m.kind) {
                MarkKind.RULE -> {
                    val was = m.rule!!.holds(t.evidence.finding); val now = if (t.after is Outcome.Missing) null else m.rule.holds(t.finding, t.after)
                    if (was == now) null else MarkTrial(m, when (now) { true -> "Your rule now passes"; false -> "Your rule no longer passes"; null -> "Your rule cannot be checked" }, now != true)
                }
                MarkKind.NUMBER -> MarkTrial(m, (t.after as? Outcome.Value)?.short ?: t.after.text, t.after is Outcome.Missing)
                else -> null
            }
        }
        val related = statements.filter { s -> s.cites.any { current(it).id in by } }
        val touched = related.filter { s -> s.cites.any { current(it).id in moved } }.map { s ->
            val left = s.cites.filter { current(it).id !in gone }
            val change = s.cites.mapNotNull { by[current(it).id] }.first { it.changed }
            StatementTrial(s, when {
                left.isEmpty() -> "Its only linked source is left out"
                change.after is Outcome.Missing -> "Still cites ${left.joinToString(" and ") { it.place }}"
                else -> "Says ${change.before.text}; this trial gives ${change.after.text}"
            }, left.isEmpty())
        }
        return Impact(trials, hit, touched, trials.count { !it.changed } + related.size - touched.size + marks.count { current(it.target).id in by } - hit.size)
    }

    /**
     * The same comparison read in each way its sources allow: which time, which edition, and whether two papers are one study.
     * Choices that depend on each other are combined only where both make sense, so no reading mixes an edition with a
     * time it does not report. How many readings agree says nothing about how likely any of them is.
     */
    fun readings(of: Evidenced, rule: Rule? = null): Readings {
        val thread = thread(of); val lead = thread.firstOrNull() ?: return Readings(emptyList(), emptyList(), emptySet(), 0)
        fun turn(f: Finding) = if (plainer(f.first.label) == plainer(lead.finding.first.label)) f else f.turned()
        val times = thread.distinctBy { it.finding.window?.words.orEmpty() }
        fun at(e: Evidenced) = thread.filter { it.finding.window?.words.orEmpty() == e.finding.window?.words.orEmpty() }
        fun editions(e: Evidenced) = generateSequence(e) { x -> x.finding.replaces?.let { byId[it] } }.take(8).toList().asReversed()
        val choices = mutableListOf<Choice>(); val index = HashMap<String, Int>()
        fun choice(key: String, c: () -> Choice) = index.getOrPut(key) { choices += c(); choices.lastIndex }
        val all = mutableListOf<Interpretation>(); var left = 0
        // Two papers can carry the same name and year; then the title tells them apart.
        fun names(of: List<Evidenced>) = of.map { citeLabel(it.source) }.let { n -> if (n.distinct().size == n.size) n else of.mapIndexed { i, e -> "${n[i]} · ${e.source.title}" }.let { t -> if (t.distinct().size == t.size) t else t.mapIndexed { i, x -> "$x (${i + 1})" } } }
        for ((t, time) in times.withIndex()) {
            val base = if (times.size > 1) mapOf(choice("time") { Choice("Which time does it mean?", times.map { it.time }) } to t) else emptyMap()
            val here = at(time); val each = here.map(::editions)
            // One study or two only matters where two papers give the same result for the same time and nobody has said.
            val twice = here.size == 2 && here.none { it.finding.repeats != null } && here.map { it.finding.first.value.compareTo(here[0].finding.first.value) }.all { it == 0 }
            for ((h, e) in here.withIndex()) {
                if (h > 0 && twice) continue
                for ((v, edition) in each[h].withIndex()) for (cohort in if (twice) listOf(0, 1) else listOf(-1)) {
                    if (all.size >= MOST_READINGS) { left++; continue }
                    val f = turn(edition.finding); val picks = base.toMutableMap()
                    if (each[h].size > 1) picks[choice("edition ${each[h].last().id}") { Choice("Which edition?", names(each[h])) }] = v
                    if (here.size > 1 && !twice) picks[choice("paper ${time.time}") { Choice("Which paper, for ${time.time}?", names(here)) }] = h
                    if (cohort >= 0) picks[choice("cohort ${time.time}") { Choice("Are ${citeLabel(here[0].source)} and ${citeLabel(here[1].source)} one study?", listOf("One study", "Two studies")) }] = cohort
                    val gap = f.gap; val amount = (gap as? Outcome.Value)?.amount
                    val ahead = when (amount?.signum()) { null -> gap.text; 0 -> "No difference"; 1 -> "${f.first.label.trim()} ahead by ${gap.size.short}"; else -> "${f.second.label.trim()} ahead by ${gap.size.short}" }
                    all += Interpretation(picks, ahead + when (cohort) { 0 -> ", shown once"; 1 -> ", shown twice"; else -> "" }, amount, rule?.holds(f))
                }
            }
        }
        val decisive = choices.indices.filter { c -> all.any { x -> c in x.picks && all.any { y -> y.picks.keys.containsAll(x.picks.keys - c) && c in y.picks && y.picks[c] != x.picks[c] && (x.picks - c).all { (k, v) -> y.picks[k] == v } && (y.conclusion != x.conclusion || y.holds != x.holds) } } }.toSet()
        return Readings(choices, all, decisive, left)
    }

    /** Each paper on its own, left out in turn: what would be lost. Only single papers are tried. */
    fun weakest(of: Evidenced): List<Pair<Doc, Impact>> = thread(of).map { it.source }.distinctBy { it.id }
        .map { it to test(of, Scenario(without = setOf(it.id))) }
        .sortedByDescending { (_, i) -> i.statements.count { it.lost } * 2 + i.marks.count { it.lost } + i.trials.count { it.after is Outcome.Missing } }

    /** Pages of the project's papers that count the same people twice. */
    fun countCandidates(project: String, words: String = ""): List<CountLead> {
        val numbers = wholes(words).map { it.value }
        return live.filter { it.kind == Kind.PDF && it.project == project }.flatMap { d -> d.pageText.flatMapIndexed { page, text -> pairedCounts(text).filter { p -> d.excerpts.none { e -> e.page == page && e.paired()?.let { it.before == p.paired.before && it.after == p.paired.after } == true } }
            .map { p -> CountLead(d, page, p, numbers.count { it == p.paired.before || it == p.paired.after || it == kotlin.math.abs(p.paired.net) } + if (p.paired.outcome.length > 2 && p.paired.outcome.take(4).lowercase() in plainer(words)) 1 else 0) } } }.sortedByDescending { it.score }
    }
    /** Records that may settle these counts: a row about the same number of people, or about no stated number. Never the page the counts came from. */
    fun rowCandidates(c: Counted): List<RowLead> = live.filter { it.kind == Kind.PDF && it.project == c.source.project }.flatMap { d ->
        d.pageText.flatMapIndexed { page, text -> if (d.id == c.source.id && page == c.excerpt.page) emptyList() else rowsIn(text, c.paired).filter { r -> (r.row.total == null || r.row.total == c.paired.total) &&
            d.excerpts.none { e -> e.page == page && e.row()?.let { it.quantity == r.row.quantity && it.count == r.row.count } == true } }.map { RowLead(d, page, it) } } }

    /** Passages in the project's papers that could be what a mark or an existing finding is about. */
    fun candidates(project: String, words: String = "", like: Finding? = null): List<Lead> {
        val numbers = Regex("""\d+(?:\.\d+)?""").findAll(words).map { BigDecimal(it.value) }.toList()
        val time = Window.of(words)
        // Another edition of a paper already in the comparison is a correction to review, not a second study.
        val held = if (like == null) emptySet() else all.filter { it.finding.key == like.key }.flatMapTo(hashSetOf()) { workKeys(it.source) }
        val holders = if (like == null) emptySet() else all.filter { it.finding.key == like.key }.mapTo(hashSetOf()) { it.source.id }
        return live.filter { it.kind == Kind.PDF && it.project == project && (it.id in holders || workKeys(it).none { k -> k in held }) }.flatMap { d ->
            d.pageText.flatMapIndexed { page, text ->
                proposals(text).filter { p ->
                    (like == null || p.finding.key == like.key) && d.excerpts.none { e -> e.page == page && e.finding()?.let { f ->
                        f.key == p.finding.key && p.finding.along(f).first.value.compareTo(f.first.value) == 0 && f.window?.same(p.finding.window) != false } == true }
                }.map { p ->
                    val f = p.finding
                    val gap = (f.gap as? Outcome.Value)?.amount?.abs()
                    val score = (if (numbers.any { gap != null && it.compareTo(gap) == 0 }) 4 else 0) +
                        (if (numbers.any { it.compareTo(f.first.value) == 0 || it.compareTo(f.second.value) == 0 }) 2 else 0) +
                        (if (time != null && f.window?.same(time) == true) 4 else 0) + (if (f.window != null) 1 else 0)
                    Lead(d, page, p, score)
                }
            }
        }.sortedByDescending { it.score }
    }
}

private val reason = Regex("""\b(?:deliberately|intentionally|on purpose|in order to \p{L}+|so as to \p{L}+|to (?:save|avoid|hide|protect|please|punish) \p{L}+|because(?: of)?|due to|thanks to|as a result of|led to|caused|resulted in)\b""", RegexOption.IGNORE_CASE)

/** Why a sentence about two counts is questioned, in words that do not need the arithmetic. */
fun explain(claim: Claim, standing: Standing, open: Fit.Open): String {
    if (claim.also != null) { // Two things said at once: the one that fails is explained, or that they cannot both be so.
        val each = claim.all.map { it.copy(also = null) }.map { it to judge(it, open).standing }
        each.firstOrNull { it.second == Standing.CONTRADICTED }?.let { return explain(it.first, it.second, open) }
        if (standing == Standing.CONTRADICTED) return "These counts rule out both being true together."
        each.firstOrNull { it.second != Standing.REQUIRED }?.let { return explain(it.first, it.second, open) }
    }
    val p = open.paired; val who = p.people.ifBlank { "people" }; val r = open.range(claim.quantity)
    val net = if (claim.quantity != Quantity.NET && p.net != 0L && claim.number == kotlin.math.abs(p.net) && !open.settled) "${grouped(kotlin.math.abs(p.net))} is the net ${if (p.net > 0) "increase" else "fall"}, not a count of who changed. " else ""
    if (claim.quantity == Quantity.FIRST || claim.quantity == Quantity.SECOND) return "The count is ${grouped(r.first)}${p.at(if (claim.quantity == Quantity.FIRST) p.first else p.second)}."
    val said = if (claim.quantity == Quantity.NET) "The totals went from ${grouped(p.before)} to ${grouped(p.after)}." else if (r.first == r.last) "${if (open.recorded) "With the record, it is" else "With these totals it has to be"} ${grouped(r.first)}." else {
        val verb = p.inWords(claim.quantity)
        if (claim.quantity == Quantity.CHANGED) "Between ${grouped(r.first)} and ${grouped(r.last)} $who could have changed." else "Between ${grouped(r.first)} and ${grouped(r.last)} $who could have ${if (verb.startsWith("became ")) "become " + verb.removePrefix("became ") else if (verb.startsWith("were ")) "been " + verb.removePrefix("were ") else verb}."
    }
    return if (standing == Standing.CONTRADICTED) "These counts rule this out. $said" else net + said
}

// ---- The same sentence under different, named assumptions ----

/** Something a reader has to settle before the sentence means one thing. */
data class Choice(val ask: String, val options: List<String>)
/** One way of settling all of them. A choice that does not matter in this reading is left out of [picks]. */
data class Interpretation(val picks: Map<Int, Int>, val conclusion: String, val amount: java.math.BigDecimal?, val holds: Boolean?)
/** [decisive] are the choices that change the conclusion when only they change. [left] counts readings that were not tried. */
data class Readings(val choices: List<Choice>, val all: List<Interpretation>, val decisive: Set<Int>, val left: Int) {
    val conclusions get() = all.groupBy { it.conclusion to it.holds }
}
const val MOST_READINGS = 32

/** Two counts on a page, offered for checking. */
data class CountLead(val source: Doc, val page: Int, val proposal: PairedProposal, val score: Int) {
    val passage: Excerpt? get() = source.excerpts.firstOrNull { e -> e.page == page && e.hash == source.pdfHash && e.finding() == null && e.paired() == null && e.row() == null &&
        e.quote.isNotBlank() && pairedCounts(e.quote).any { it.paired.before == proposal.paired.before && it.paired.after == proposal.paired.after && it.paired.total == proposal.paired.total } }
}
/** A row about counts already confirmed, on some other page. */
data class RowLead(val source: Doc, val page: Int, val proposal: RowProposal)

/** A place in a paper that may hold the evidence, with why it was offered. */
data class Lead(val source: Doc, val page: Int, val proposal: Proposal, val score: Int) {
    /** A passage already saved from these words, so that what cites it gains its values too. */
    val passage: Excerpt? get() = source.excerpts.firstOrNull { e -> e.page == page && e.hash == source.pdfHash && e.finding() == null &&
        e.quote.isNotBlank() && proposals(e.quote).any { p -> p.finding.key == proposal.finding.key && p.finding.along(proposal.finding).let { it.first.value.compareTo(proposal.finding.first.value) == 0 && it.second.value.compareTo(proposal.finding.second.value) == 0 } } }
}

private val figure = Regex("""(?<![\p{L}\d.,])(\d+(?:\.\d+)?)[\s-]?(%|percentage[\s-]points?\b|percent\b|per cent\b|points?\b|pp\b)""", RegexOption.IGNORE_CASE)
private val notAResult = Regex("""^[\s-]*(?:CI\b|CrI\b|HDI\b|(?:confidence|credible)(?:[\s-]+(?:interval|level|limit|region|band|bound)s?\b|\s*(?:[,;.:(\[]|$))|significance\b)""", RegexOption.IGNORE_CASE)
/** The rest of "5-point Likert scale". Only points make a scale: "40% in large-scale trials" is a result. */
private val ofAScale = Regex("""^[\s-]+(?:(?!(?:in|on|at|of|for|to|by|across|from|with|over|under|after|during|and)\b)\p{L}+[\s-]+){0,2}scales?\b""", RegexOption.IGNORE_CASE)
private val level = Regex("""(?:confidence|credible)\s+(?:level|interval|limit)s?\s*(?:of|at|:|=|\()?\s*$""", RegexOption.IGNORE_CASE)
/** Percentages and points that can be a result: not the 95% of a confidence interval, and not the points of a 7-point scale. */
internal fun figures(text: String): List<MatchResult> = figure.findAll(text).filter { m -> val after = text.substring(m.range.last + 1); !notAResult.containsMatchIn(after) && !(inPoints(m) && ofAScale.containsMatchIn(after)) && !level.containsMatchIn(text.substring(0, m.range.first)) }.toList()
private fun says(quote: String, n: BigDecimal, points: Boolean) = figures(quote).any { BigDecimal(it.groupValues[1]).compareTo(n) == 0 && inPoints(it) == points }
/** The same values, with the groups in the order [other] names them. */
internal fun Finding.along(other: Finding) = if (plainer(first.label) == plainer(other.first.label)) this else turned()
/** The same sentence with its difference widened to what every reading allows. Null when the readings do not even agree who is ahead. */
fun survives(s: Statement, flag: Flag, r: Readings): String? {
    val amounts = r.all.mapNotNull { it.amount }; if (amounts.isEmpty() || amounts.size != r.all.size || r.left > 0) return null
    if (amounts.any { it.signum() > 0 } && amounts.any { it.signum() < 0 } || flag.check !in setOf(Check.NUMBER, Check.EDITION)) return null
    val low = amounts.minOf { it.abs() }; val high = amounts.maxOf { it.abs() }
    return unitBefore(if (low.compareTo(high) == 0) Outcome.Value(low, "%").title else "between ${plain(low)} and ${plain(high)} percentage points", s.doc.text.substring(flag.end))
}

private val amountNoun = Regex("""^\s+(?:(?:\p{L}+)\s+)?(?:gain|increase|rise|improvement|jump|drop|fall|decline|decrease|difference|gap|reduction|advantage|lead|benefit)\b""", RegexOption.IGNORE_CASE)
/** Before a noun the unit is an adjective: “a 14% gain” becomes “a 14-percentage-point gain”, not “a 14 percentage points gain”. */
internal fun unitBefore(value: String, rest: String): String = if (!amountNoun.containsMatchIn(rest) || Regex("""^\s+(?:is|was|of|for|in|on|at|and|or|than)\b""", RegexOption.IGNORE_CASE).containsMatchIn(rest)) value else
    value.replace(Regex("""^between (\S+) and (\S+) (percentage )?points?$""")) { m -> "${m.groupValues[1]}- to ${m.groupValues[2]}-${if (m.groupValues[3].isEmpty()) "" else "percentage-"}point" }
        .replace(Regex("""^(\S+) (percentage )?points?$""")) { m -> "${m.groupValues[1]}-${if (m.groupValues[2].isEmpty()) "" else "percentage-"}point" }
private fun inPoints(m: MatchResult) = m.groupValues[2].lowercase().let { it.startsWith("percentage") || it.startsWith("point") || it == "pp" }
private val everyone = Regex("""\b(?:everyone|everybody|anyone|no one|nobody|always|never|universally|all (?:people|students|learners|pupils|readers|adults|children))\b""", RegexOption.IGNORE_CASE)

/** Each sentence that holds a link to a passage, with those links. A citation after the full stop belongs to the sentence before it. */
internal fun blocks(text: String): List<Pair<IntRange, List<FolioLink>>> {
    val links = folioLinks(text).filter { it.kind == LinkKind.EXCERPT }
    if (links.isEmpty()) return emptyList()
    val out = mutableListOf<Pair<IntRange, List<FolioLink>>>()
    var from = 0
    for (line in text.split('\n')) {
        val to = from + line.length
        val here = links.filter { it.start in from until to }
        if (here.isNotEmpty()) {
            val cuts = mutableListOf(from)
            for (m in Regex("""[.!?][”"’')]?\s+""").findAll(line)) {
                val at = from + m.range.last + 1
                if (links.any { at - 1 in it.start until it.end } || shortened(line, m.range.first)) continue
                cuts += at
            }
            cuts += to
            val parts = cuts.zipWithNext().filter { it.first < it.second }.toMutableList()
            // A part that is only links and punctuation joins the one before it.
            var i = 1
            while (i < parts.size) {
                val (a, b) = parts[i]
                val bare = StringBuilder(text.substring(a, b)).also { w -> here.forEach { l -> for (k in maxOf(l.start, a) until minOf(l.end, b)) w[k - a] = ' ' } }
                if (bare.none(Char::isLetterOrDigit)) { parts[i - 1] = parts[i - 1].first to b; parts.removeAt(i) }
                else {
                    // “Sentence. [Citation] Next sentence”: the citation closes the sentence before it.
                    val head = here.filter { it.start >= a && text.substring(a, it.start).isBlank() }.maxByOrNull { it.end }
                    if (head != null && head.end < b) { parts[i - 1] = parts[i - 1].first to head.end; parts[i] = head.end to b }
                    i++
                }
            }
            for ((a, b) in parts) {
                val mine = here.filter { it.start >= a && it.end <= b }
                if (mine.isNotEmpty()) out += (a until b) to mine
            }
        }
        from = to + 1
    }
    return out
}

// ---- A corrected edition ----

/** The same group is still ahead. Only then can a difference in a sentence be brought up to date by changing the number. */
internal fun sameWay(a: Finding, b: Finding): Boolean {
    val x = (a.gap as? Outcome.Value)?.amount?.signum() ?: return false; val y = (b.gap as? Outcome.Value)?.amount?.signum() ?: return false
    return x == y || x == 0 || y == 0
}

// Words the person chose to leave as they are. Kept with the draft they stand in, as one of the tags Folio keeps for
// itself, so they are as private as the draft and say nothing to anyone else who cites the passage.
private const val KEPT = "folio-kept:"
/** Tags Folio keeps for itself, not for a person to read or edit. */
fun ownTag(tag: String) = tag.startsWith("folio-") || tag.startsWith(folio.answer.Answer.TAG) || tag.startsWith("folio-version:") || tag.startsWith("ocr-page-") || folio.compute.sumTag(tag)

fun Doc.keep(evidence: String, phrase: String, day: String): Doc =
    if (evidence to plainer(phrase.replace(',', ' ')) in kept()) this else copy(tags = tags + "$KEPT$day:$evidence:${phrase.replace(',', ' ').replace(Regex("\\s+"), " ").trim()}")

/** What was kept in this draft: the passage it was asked about and the words, with the day. */
fun Doc.kept(): Map<Pair<String, String>, String> = tags.filter { it.startsWith(KEPT) }.mapNotNull { t ->
    t.removePrefix(KEPT).split(':', limit = 3).takeIf { it.size == 3 }?.let { (day, evidence, phrase) -> (evidence to plainer(phrase)) to day }
}.toMap()

/** One exact change to a draft, offered for review. */
data class Edit(val start: Int, val end: Int, val before: String, val after: String)

/** The same comparison found in another edition of a paper: what it said, what it says, and what that touches. */
data class Correction(val old: Evidenced, val paper: Doc, val page: Int, val proposal: Proposal, val touches: List<Statement>) {
    val now: Finding get() = proposal.finding.copy(repeats = old.finding.repeats, replaces = old.id,
        sample = proposal.finding.sample.ifBlank { old.finding.sample }, window = proposal.finding.window ?: old.finding.window)
    /** What it said and what it says, both with the group that was ahead first. */
    val told: Pair<Finding, Finding> get() = if (old.finding.ahead() != old.finding) old.finding.turned() to now.turned() else old.finding to now
    /** The smallest edits that keep the writer's sentence: only figures that came from the old values. */
    fun edits(s: Statement): List<Edit> {
        // Both editions told with the group that was ahead first.
        val turn = old.finding.ahead() != old.finding
        val was = if (turn) old.finding.turned() else old.finding; val now = if (turn) this.now.turned() else this.now
        val same = sameWay(was, now)
        // What another cited passage also reports may be that passage's number, so it is not touched.
        val others = s.cites.filter { it.id != old.id }.map { it.finding.ahead() }
        fun shared(n: BigDecimal, points: Boolean) = s.beside.any { says(it, n, points) } || others.any { f -> if (points) (f.gap as? Outcome.Value)?.amount?.abs()?.compareTo(n) == 0
            else listOf(f.first.value, f.second.value).any { it.compareTo(n) == 0 } || (relative(f.first, f.second) as? Outcome.Value)?.amount?.abs()?.setScale(n.scale(), java.math.RoundingMode.HALF_UP)?.compareTo(n) == 0 }
        val gaps = (was.gap as? Outcome.Value) to (now.gap as? Outcome.Value)
        fun next(n: BigDecimal, points: Boolean): String? {
            val direct = if (points) emptyList() else listOf(was.first to now.first, was.second to now.second).filter { it.first.value.compareTo(n) == 0 }
            // Both groups had this value and no longer do: which one the sentence means is for the writer to say.
            if (direct.size == 2 && direct[0].second.value.compareTo(direct[1].second.value) != 0) return null
            if (direct.isNotEmpty()) return direct[0].second.title
            if (!points) {
                val a = (relative(was.first, was.second) as? Outcome.Value)?.amount; val b = (relative(now.first, now.second) as? Outcome.Value)?.amount
                if (same && a != null && b != null && a.abs().setScale(n.scale(), java.math.RoundingMode.HALF_UP).compareTo(n) == 0) return plain(b.abs().setScale(n.scale(), java.math.RoundingMode.HALF_UP)) + "%"
            }
            // Also a gap written as “14%”: the new words say percentage points, which is what it is.
            return gaps.second?.size?.title?.takeIf { same && gaps.first?.amount?.abs()?.compareTo(n) == 0 }
        }
        val links = folioLinks(s.doc.text)
        return figures(s.text).mapNotNull { m ->
            val at = s.start + m.range.first
            if (links.any { at in it.start until it.end }) return@mapNotNull null
            val points = inPoints(m)
            val n = BigDecimal(m.groupValues[1])
            if (shared(n, points)) return@mapNotNull null
            var after = next(n, points) ?: return@mapNotNull null
            // Keep the writer's own wording for the unit: “14 points” becomes “4 points”.
            if (points && m.groupValues[2].lowercase().startsWith("point")) after = after.replace("percentage ", "")
            if (points && m.groupValues[2].equals("pp", true)) after = after.substringBefore(' ') + " pp"
            after = unitBefore(after, s.text.substring(m.range.last + 1))
            if (after == m.value) null else Edit(at, at + m.value.length, m.value, after)
        }
    }
}

/**
 * Where another edition reports a comparison the person already confirmed. The two papers must already be known as
 * versions of one work, and one that is dated earlier is never offered as a correction. A similar title is never enough.
 */
fun corrections(paper: Doc, docs: List<Doc>, isPrivate: (Doc) -> Boolean = { it.localOnly },
                evidence: Evidence = Evidence(docs, isPrivate, isPrivate(paper))): List<Correction> {
    fun year(d: Doc) = Regex("""\d{4}""").find(d.source.date)?.value?.toInt()
    val held = evidence.all.mapTo(hashSetOf()) { it.source.id }
    if (held.isEmpty() || paper.kind != Kind.PDF) return emptyList()
    val older = versions(paper, docs.filter { it.id in held }, isPrivate).filter { v ->
        v.kind != VersionKind.IDENTICAL && (year(paper) ?: 0).let { mine -> year(v.other).let { it == null || mine == 0 || mine >= it } } }.mapTo(hashSetOf()) { it.other.id }
    if (older.isEmpty()) return emptyList()
    val found = paper.pageText.flatMapIndexed { page, text -> proposals(text).map { page to it } }
    return evidence.all.filter { it.source.id in older && evidence.replacement(it) == null && it.finding.replaces == null }.mapNotNull { old ->
        val f = old.finding
        val same = found.filter { (_, p) -> p.finding.key == f.key && (f.window == null || p.finding.window == null || f.window.same(p.finding.window)) }
        // Two different answers for the same question are for the person to sort out, not for a guess.
        val hit = same.distinctBy { it.second.finding.along(f).let { x -> x.first.value.stripTrailingZeros() to x.second.value.stripTrailingZeros() } }.singleOrNull() ?: return@mapNotNull null
        val straight = if (plainer(hit.second.finding.first.label) == plainer(f.first.label)) hit.second
            else hit.second.copy(finding = hit.second.finding.copy(first = hit.second.finding.second, second = hit.second.finding.first))
        if (straight.finding.first.value.compareTo(f.first.value) == 0 && straight.finding.second.value.compareTo(f.second.value) == 0) return@mapNotNull null
        Correction(old, paper, hit.first, straight, evidence.statements.filter { s -> s.cites.any { it.id == old.id } })
    }
}

/** Every correction waiting in a library, looking only at papers that are versions of something already linked. */
fun waiting(docs: List<Doc>, evidence: Evidence, isPrivate: (Doc) -> Boolean = { it.localOnly }): List<Correction> =
    evidence.all.map { it.source }.distinctBy { it.id }.flatMap { versions(it, docs, isPrivate) }.map { it.other }.distinctBy { it.id }
        .flatMap { corrections(it, docs, isPrivate, evidence) }

/** Raised when the words or papers under a proposal are no longer the ones it was made from. */
class Outdated(message: String) : Exception(message)

/**
 * The documents to write, each with what it was based on, for accepting a correction in the chosen sentences.
 * Nothing is written here. Sentences that were not chosen keep their words and their link to the older edition.
 */
fun accept(c: Correction, chosen: List<Statement>, docs: List<Doc>, rects: List<Rect>, label: String = (c.page + 1).toString()): List<Pair<Doc, Doc>> {
    val now = docs.associateBy { it.id }
    val paper = now[c.paper.id]?.takeIf { !it.deleted && it.pdfHash == c.paper.pdfHash } ?: throw Outdated("This paper changed. Review it again.")
    if (docs.none { d -> !d.deleted && d.id == c.old.source.id && d.excerpts.any { it.id == c.old.id && it.finding() == c.old.finding } })
        throw Outdated("The earlier passage changed. Review it again.")
    if (docs.any { d -> !d.deleted && d.excerpts.any { it.finding()?.replaces == c.old.id } }) throw Outdated("This correction was already accepted.")
    val passage = Excerpt(id = uid(), sourceId = paper.id, hash = requireNotNull(paper.pdfHash), page = c.page, label = label, rects = rects,
        quote = c.proposal.quote, role = c.old.excerpt.role, claim = c.old.excerpt.claim).with(c.now, "")
    val drafts = chosen.groupBy { it.doc.id }.map { (id, list) ->
        val base = now[id] ?: throw Outdated("A draft is gone. Review it again.")
        if (base.text != list.first().doc.text || base.localOnly != list.first().doc.localOnly) throw Outdated("The draft changed. Review it again.")
        if (paper.localOnly && !base.localOnly) throw Outdated("A private paper cannot be cited in a shared draft.")
        val cite = citation(paper, passage)
        val changes = list.flatMap { s ->
            c.edits(s).map { Triple(it.start, it.end, it.after) } +
                folioLinks(base.text).filter { it.kind == LinkKind.EXCERPT && it.id == c.old.id && it.start >= s.start && it.end <= s.end }.map { Triple(it.start, it.end, cite) }
        }
        var text = base.text
        for ((a, b, to) in changes.sortedByDescending { it.first }) text = text.replaceRange(a, b, to)
        base.copy(text = text) to base
    }
    return listOf(paper.copy(excerpts = paper.excerpts + passage) to paper) + drafts
}
