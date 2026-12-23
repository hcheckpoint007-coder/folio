package folio.research

import folio.Doc
import folio.Kind
import folio.answer.Attention
import folio.answer.Block
import folio.answer.Graph
import folio.answer.Live
import folio.answer.Part
import folio.answer.Rates
import folio.compute.Exact
import folio.compute.Refused
import folio.uid
import java.math.BigDecimal
import java.time.LocalDate

/**
 * Something to work out whose answer Folio can show the ground for. It starts from the numbers of the person's own notes and goes on with
 * new ones, so that a right answer is not just a remembered one. [n] is all there is to it: the question, the answer, the hints and the
 * usual slips follow from these numbers, the same on every device.
 */
data class Exercise(val skill: Skill, val n: List<Long>, /** Where the numbers stand, or blank when they are new. */ val from: String = "") {
    enum class Skill(val title: String) { POINTS("Points between two percentages"), RELATIVE("How much more, in percent"), TURN("Where a parabola turns"), TOGETHER("A rate over groups of different size"), SHARE("Attention after dividing") }
    private fun e(i: Int) = Exact.of(n[i])
    private val hundred get() = Exact.of(100L)
    val ask: String get() = when (skill) {
        Skill.POINTS -> "One group reached ${n[0]}%, the other ${n[1]}%. How many percentage points lie between them?"
        Skill.RELATIVE -> "One group reached ${n[0]}%, the other ${n[1]}%. By how many percent is the first higher than the second?"
        Skill.TURN -> "y = ${signed(n[0], "x²", true)}${signed(n[1], "x")}${signed(n[2], "")}. At which x does it turn?"
        Skill.TOGETHER -> "${n[0]} of ${n[1]} easy tasks and ${n[2]} of ${n[3]} hard ones went well. What share of all tasks went well?"
        Skill.SHARE -> "Two words have the scores ${minus(n[0])} and ${minus(n[1])}, and dₖ is ${n[2]}. After dividing by √dₖ, what share of the attention does the second word get?" }
    private fun signed(v: Long, unit: String, first: Boolean = false) = if (v == 0L) "" else (if (first) (if (v < 0) "−" else "") else if (v < 0) " − " else " + ") + (Math.abs(v).let { if (it == 1L && unit.isNotEmpty()) "" else it.toString() }) + unit
    private fun minus(v: Long) = v.toString().replace('-', '−')
    private val percent get() = skill == Skill.TOGETHER || skill == Skill.SHARE || skill == Skill.RELATIVE
    private fun weight(divide: Boolean): Exact { val w = if (divide) Attention.softmax(listOf(n[0] / Math.sqrt(n[2].toDouble()), n[1] / Math.sqrt(n[2].toDouble()))) else Attention.softmax(listOf(n[0].toDouble(), n[1].toDouble())); return Exact.of(BigDecimal(w[1]).setScale(12, java.math.RoundingMode.HALF_EVEN)) * hundred }
    /** In percent where a share is asked for. */
    val answer: Exact get() = when (skill) { Skill.POINTS -> e(0) - e(1); Skill.RELATIVE -> (e(0) - e(1)) / e(1) * hundred; Skill.TURN -> Exact.of(-n[1]) / Exact.of(2 * n[0]); Skill.TOGETHER -> (e(0) + e(2)) / (e(1) + e(3)) * hundred; Skill.SHARE -> weight(true) }
    /** What people often give instead, with what it would be the answer to. */
    val slips: List<Pair<Exact, String>> get() = when (skill) {
        Skill.POINTS -> listOf((e(0) - e(1)) / e(1) * hundred to "That is how much higher the first is in percent. Points are the plain difference.")
        Skill.RELATIVE -> listOf(e(0) - e(1) to "Those are the points between them. Percent more compares the difference with the second value.", (e(0) - e(1)) / e(0) * hundred to "That compares the difference with the first value. Take the second, which it is higher than.")
        Skill.TURN -> listOf(e(1) / Exact.of(2 * n[0]) to "The sign is turned round. It is −b / 2a.", Exact.of(-n[1]) / e(0) to "Half of that. It is −b / 2a and not −b / a.")
        Skill.TOGETHER -> listOf((e(0) / e(1) + e(2) / e(3)) / Exact.of(2L) * hundred to "That is the average of the two shares, as if both groups had the same size. Add up the tasks first.")
        Skill.SHARE -> listOf(weight(false) to "That is the share without dividing. Divide both scores by √dₖ first.", hundred - weight(true) to "That is the first word’s share.") }.filter { it.first != answer }
    val hints: List<String> get() = when (skill) {
        Skill.POINTS -> listOf("Points are a plain difference.", "${n[0]} − ${n[1]}"); Skill.RELATIVE -> listOf("Compare the difference with the second value.", "(${n[0]} − ${n[1]}) / ${n[1]}")
        Skill.TURN -> listOf("A parabola y = ax² + bx + c turns at −b / 2a.", "a is ${minus(n[0])} and b is ${minus(n[1])}"); Skill.TOGETHER -> listOf("Add up everything that went well, and all tasks.", "(${n[0]} + ${n[2]}) / (${n[1]} + ${n[3]})")
        Skill.SHARE -> listOf("√${n[2]} = ${Live.say(Exact.of(BigDecimal(Math.sqrt(n[2].toDouble()))), 3)}. Divide both scores by it.", "The share of the second is e to its score, over the sum of both.") }
    val worked: String get() = when (skill) { Skill.POINTS -> "${n[0]} − ${n[1]} = ${say()} percentage points"; Skill.RELATIVE -> "(${n[0]} − ${n[1]}) / ${n[1]} = ${say()}%"; Skill.TURN -> "−b / 2a = ${minus(-n[1])} / ${minus(2 * n[0])} = ${say()}"; Skill.TOGETHER -> "(${n[0]} + ${n[2]}) / (${n[1]} + ${n[3]}) = ${say()}%"; Skill.SHARE -> "The scores become ${num(n[0] / Math.sqrt(n[2].toDouble()))} and ${num(n[1] / Math.sqrt(n[2].toDouble()))}. The second gets ${say()}%." }
    private fun num(v: Double) = Live.say(Exact.of(BigDecimal(v).setScale(3, java.math.RoundingMode.HALF_EVEN)))
    private fun say() = Live.say(answer, 2)

    data class Judged(/** Null when it is no number. */ val right: Boolean?, val says: String, /** The slip it shows, in one word for a record. */ val slip: String = "")
    /** A whole number, a fraction, a share between 0 and 1 and a percentage are all fine. What was rounded is right when it was rounded rightly. */
    fun judge(typed: String): Judged {
        val t = typed.trim().lowercase().replace(Regex("""\s*(?:percentage\s+)?(?:points?|pp|percent|%)\s*$"""), "").removePrefix("x =").removePrefix("x=").replace(Regex("""^[≈~]\s*"""), "").trim(); if (t.isEmpty()) return Judged(null, "Write a number."); val v = try { Live.number(t.replace(Regex("""(?<=\d),(?=\d{3}(?!\d))"""), "")) } catch (e: Refused) { return Judged(null, e.why) }
        val marked = '%' in typed || "percent" in typed.lowercase() || "point" in typed.lowercase(); val places = t.substringAfter('.', "").length.takeIf { '/' !in t }
        fun same(a: Exact, loose: Boolean = false): Boolean { if (v == a || percent && !marked && v * hundred == a) return true; if (places == null) return false; fun near(x: Exact, p: Int) = a.decimal(java.math.MathContext(30)).let { m -> val s = (x).decimal(java.math.MathContext(30)); (m - s).abs() <= BigDecimal.ONE.movePointLeft(p).divide(BigDecimal(2)) }
            // What someone meant can be told from fewer places than a right answer needs.
            if (loose) { val m = a.decimal(java.math.MathContext(30)); fun close(x: Exact, p: Int) = near(x, p) && (m - x.decimal(java.math.MathContext(30))).abs() <= m.abs().movePointLeft(1)
            return close(v, places) || percent && !marked && places > 0 && close(v * hundred, places - 2) }
            // At least as exact as a whole percent, or two places where no percent is meant.
            return if (percent) near(v, places) && (places > 0 || a.abs10()) || !marked && places >= 2 && near(v * hundred, places - 2) else places >= 2 && near(v, places) }
        if (same(answer)) return Judged(true, "Right. $worked"); // Rounded too far is not a mistake, and must not be taken for one.
        if (same(answer, true)) return Judged(null, "That is right as far as it goes. Give one more place.")
        slips.firstOrNull { same(it.first, true) }?.let { return Judged(false, it.second, it.second.substringBefore('.').take(60)) }
        return Judged(false, if (skill == Skill.TOGETHER || skill == Skill.SHARE) (if (v > hundred) "A share cannot be more than 100%." else "Not yet.") else if (v == -answer && answer != Exact.of(0L)) "The size is right. Look at the sign." else "Not yet.") }
    private fun Exact.abs10() = this >= Exact.of(10L) || this <= Exact.of(-10L)

    /** The same kind of question with numbers nobody has seen here. */
    fun fresh(seed: Long): Exercise { val r = java.util.Random(seed * 31 + skill.ordinal); fun of(a: Int, b: Int) = (a + r.nextInt(b - a + 1)).toLong()
        val next = when (skill) { Skill.POINTS, Skill.RELATIVE -> of(15, 60).let { b -> listOf(b + of(4, 30), b) }; Skill.TURN -> listOf(listOf(-3L, -2, -1, 1, 2, 3)[r.nextInt(6)], listOf(-12L, -9, -8, -6, -4, 3, 4, 6, 8, 10)[r.nextInt(10)], of(-9, 9)); Skill.TOGETHER -> { val (p, q) = if (r.nextBoolean()) 10L to of(6, 12) * 10 else of(6, 12) * 10 to 10L; listOf(p * of(5, 9) / 10, p, q * of(2, 8) / 10, q) }; Skill.SHARE -> listOf(of(0, 2), of(3, 6), listOf(4L, 9, 16)[r.nextInt(3)]) }
        return Exercise(skill, next).let { if (it.n == n) fresh(seed + 7919) else it } }

    companion object {
        /** What can be practised with the numbers that stand in an answer. */
        fun from(blocks: List<Block>, place: String): List<Exercise> = blocks.flatMap { b -> when (val l = Live.of(b)) {
            is Graph -> l.parts.mapNotNull { p -> p.whole()?.let { runCatching { it.longValueExact() }.getOrNull() } }.takeIf { it.size == 3 && it[2] != 0L && it[1] != 0L && it.all { v -> Math.abs(v) < 1000 } }?.let { (c, x, a) -> listOf(Exercise(Skill.TURN, listOf(a, x, c), place)) } ?: emptyList()
            is Rates -> l.counts.firstOrNull { r -> r.second.size == 2 && r.second.all { it.second > 0 } && r.second[0].second != r.second[1].second }?.let { r -> listOf(Exercise(Skill.TOGETHER, r.second.flatMap { listOf(it.first, it.second) }, place)) } ?: emptyList()
            is Attention -> l.raw.takeIf { it.size >= 2 && it.take(2).all { v -> v == Math.rint(v) && Math.abs(v) < 30 } && it[0] != it[1] }?.let { listOf(Exercise(Skill.SHARE, listOf(it[0].toLong(), it[1].toLong(), l.dimension.toLong()), place)) } ?: emptyList()
            null -> if (b.part == Part.CALCULATION || b.part == Part.TEXT || b.part == Part.QUOTE) shares(b.text, place) else emptyList() } }.distinctBy { it.skill }
        fun from(f: Finding, place: String): List<Exercise> = f.ahead().let { if (it.first.unit != "%" || it.second.unit != "%") emptyList() else pair(it.first.value, it.second.value, place) }
        private fun shares(t: String, place: String): List<Exercise> { val v = Regex("""(?<![\d.,])(\d{1,2})\s?%""").findAll(t).map { it.groupValues[1].toBigDecimal() }.toList().distinct(); return if (v.size != 2) emptyList() else pair(maxOf(v[0], v[1]), minOf(v[0], v[1]), place) }
        private fun pair(a: BigDecimal, b: BigDecimal, place: String): List<Exercise> { val (x, y) = listOf(a, b).map { runCatching { it.longValueExact() }.getOrNull() ?: return emptyList() }; return if (x <= y || y <= 0) emptyList() else listOf(Exercise(Skill.POINTS, listOf(x, y), place), Exercise(Skill.RELATIVE, listOf(x, y), place)) }
    }
}

/** How an attempt came about. Only what was worked out without help counts as shown. */
enum class Help(val title: String) { NONE("without help"), HINT("with a hint"), SHOWN("after seeing it worked out"), AI("with an AI") }
data class Attempt(val day: LocalDate, val what: String, val help: Help, val right: Boolean, val note: String)

private const val PRACTICE = "folio-practice"
private val tried = Regex("""^- (\d{4}-\d{2}-\d{2}) · (.+?) · (without help|with a hint|after seeing it worked out|with an AI) · (right|not yet)(?: · (.*))?$""")
/** A record exists only where someone asked for one. It is a note they can read, correct, export and delete, and deleting it forgets everything in it. */
fun newRecord(project: String, private: Boolean): Doc = Doc(id = uid(), title = "Practice: $project", kind = Kind.DRAFT, project = project, localOnly = private, tags = listOf(PRACTICE), text = "# Practice: $project\n\nWhat I worked out here. I can change or remove any line, or delete this note to forget all of it.\n")
val Doc.isRecord get() = PRACTICE in tags && !deleted
/** What was practised from private notes goes only into a record that stays private too. */
fun List<Doc>.record(project: String, private: Boolean = false): Doc? = filter { it.isRecord && it.project == project && (!private || it.localOnly) }.minByOrNull { it.localOnly }
fun Doc.attempts(): List<Attempt> = if (!isRecord) emptyList() else text.lines().mapNotNull { l -> tried.matchEntire(l.trim())?.destructured?.let { (d, w, h, r, n) -> runCatching { Attempt(LocalDate.parse(d), w, Help.entries.first { it.title == h }, r == "right", n) }.getOrNull() } }
fun Doc.recording(a: Attempt): Doc { require(isRecord); fun one(t: String) = t.replace(Regex("\\s+"), " ").replace("·", ",").trim()
    return copy(text = text.trimEnd() + "\n- ${a.day} · ${one(a.what)} · ${a.help.title} · ${if (a.right) "right" else "not yet"}" + (if (a.note.isBlank()) "" else " · ${one(a.note)}") + "\n") }

/** What the lines say, worked out new each time. It says what was shown and on which days. It never says that something is mastered. */
class Progress(val what: String, val says: String, val due: LocalDate?)
fun List<Attempt>.standing(today: LocalDate): List<Progress> = groupBy { it.what }.map { (what, all) -> val shown = all.filter { it.right && it.help == Help.NONE }; val days = shown.map { it.day }.distinct().sorted(); val last = all.maxOf { it.day }
    // Right without help since the last time it went wrong or needed help. Each such day doubles the wait, roughly.
    val run = all.sortedBy { it.day }.takeLastWhile { it.right && it.help == Help.NONE }.map { it.day }.distinct().size; val wait = listOf(1L, 1, 3, 7, 21, 60).getOrElse(run) { 60 }; val slip = all.filter { !it.right && it.note.isNotBlank() }.groupingBy { it.note.substringAfter("→ ").substringAfter(": ", "") }.eachCount().filter { it.key.isNotBlank() && it.value >= 2 }.maxByOrNull { it.value }
    Progress(what, (if (days.isEmpty()) "Not yet right without help." else "Right without help ${if (shown.size == 1) "once" else "${shown.size} times"}, on ${days.size} ${if (days.size == 1) "day" else "days"}.") + (slip?.let { " ${it.value} times: ${it.key}." } ?: "") + " Last on $last.", last.plusDays(wait).let { if (it < today) today else it }) }.sortedBy { it.due }

/** What someone wrote from memory beside what stands there. Only numbers can be compared here; whether the sense is right is for the person to say. */
fun recalled(mine: String, quote: String): List<String> { fun of(t: String) = Regex("""(?<![\p{L}\d.,])\d+(?:[.,]\d+)*\s?%?""").findAll(t).map { it.value.replace(" ", "") }.distinct().toList()
    val a = of(mine); val b = of(quote)
    if (mine.isBlank()) return listOf("You wrote nothing down."); if (b.isEmpty()) return listOf("There is no number in it to compare."); val wrong = a.filter { x -> b.none { folio.correct.Quantities.same(it.removeSuffix("%"), x.removeSuffix("%")) } }; val missing = b.filter { x -> a.none { folio.correct.Quantities.same(it.removeSuffix("%"), x.removeSuffix("%")) } }
    return listOfNotNull(b.filter { it !in missing }.takeIf { it.isNotEmpty() }?.let { "Stands there: ${it.joinToString(", ")}." }, wrong.takeIf { it.isNotEmpty() }?.let { "Does not stand there: ${it.joinToString(", ")}." }, missing.takeIf { it.isNotEmpty() }?.let { "You left out: ${it.joinToString(", ")}." }) }
/** The first line of a worked sum that does not come out, counted from 1. Null when all that can be checked does. */
fun firstSlip(steps: String): Pair<Int, String>? = steps.lines().withIndex().filter { '=' in it.value || '≈' in it.value }.firstNotNullOfOrNull { (i, l) -> folio.answer.Check.sum(l)?.takeIf { it.kind == folio.answer.Remark.Kind.TROUBLE }?.let { i + 1 to it.text } }
