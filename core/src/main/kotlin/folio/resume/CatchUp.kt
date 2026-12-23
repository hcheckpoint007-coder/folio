package folio.resume

import folio.Doc
import folio.find.Amount
import folio.find.Detail
import java.math.BigDecimal

/**
 * Catch me up, without a model: where the person stopped, the one change that matters since the revision they last left or marked, and the next step,
 * in at most three lines and one action. Built only from the note's own revisions, its words and exact arithmetic. "No changes found" and "Earlier revision
 * unavailable" are different answers. Nothing is marked done, and opening a note never asks for this by itself.
 */
data class Checkpoint(val doc: String, val revision: String?, val page: Int = 0, val offset: Int? = null, val goal: String? = null, val at: Long = 0,
    /** The page by its own id, so reordering pages never moves the place. */ val pageId: String? = null,
    /** The last group of strokes written there, for a sketch with no words. */ val group: String? = null)

/** Where a line leads: a place in the note, a before-and-after pair, or a calculation shown with its inputs. */
sealed class Lead {
    data class Place(val page: Int, val offset: Int?) : Lead()
    data class Compare(val before: String, val after: String) : Lead()
    data class Sum(val inputs: List<String>, val result: String) : Lead()
    /** Straight to a group of strokes on a page, without saying what it means. */
    data class Zoom(val page: Int, val group: String) : Lead()
    /** The open actions of a note, previewed as an editable checklist from its own words. */
    data class Actions(val rows: List<String>) : Lead()
}
data class Said(val text: String, val lead: Lead)

data class CatchUp(
    val stopped: Said?, val changed: Said?, val next: Said?,
    /** What led to the suggestion, said to the person. */ val signal: String,
    val earlier: Boolean, val nothingChanged: Boolean,
    /** Every changed line, for "See all changes". */ val changes: List<Pair<String?, String?>>,
)

object CatchUps {
    private val unchecked = Regex("^\\s*[-*]?\\s*\\[ \\]\\s*(.+)$")
    /** “per night”, “a day”, “/ticket”: what one amount is for. */
    private val each = Regex("(?:\\b(?:per|a|an|each|every)\\s|/\\s?)(night|day|person|ticket|room)\\b", RegexOption.IGNORE_CASE)
    private val nights = Regex("\\b(\\d+|one|two|three|four|five|six|seven|eight|nine|ten)\\s+(nights?|days?|people|persons|tickets|rooms)\\b", RegexOption.IGNORE_CASE)
    private val small = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")

    /**
     * How many of its own unit [line] pays for (“₹4,000 per night for 3 nights”: 3 and “nights”). Null unless the line has one amount, for one kind of unit,
     * and one count of that unit: a total, or a taxi beside three nights, is not multiplied.
     */
    private fun times(line: String): Pair<Int, String>? {
        if (Detail.amounts(line).size != 1) return null
        val unit = each.findAll(line).map { it.groupValues[1].lowercase() }.toList().singleOrNull() ?: return null
        val m = nights.findAll(line).filter { val u = it.groupValues[2].lowercase(); u.removeSuffix("s") == unit || unit == "person" && u == "people" }.toList().singleOrNull() ?: return null
        val n = m.groupValues[1].toIntOrNull() ?: small.indexOf(m.groupValues[1].lowercase()); return if (n > 0) n to m.groupValues[2] else null
    }

    private fun lines(t: String) = t.lines().map { it.trim() }.filter { it.isNotEmpty() }

    /** Lines removed and added, paired where a removed line and an added one share most words: a change rather than two separate edits. */
    fun changes(before: String, after: String): List<Pair<String?, String?>> {
        val was = lines(before); val now = lines(after)
        // Counted, not only looked up: one of two equal lines taken away is a change.
        val came = now.toMutableList(); val gone = was.filter { !came.remove(it) }.toMutableList()
        fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}]+")).filter { it.length > 2 }.toSet()
        val out = ArrayList<Pair<String?, String?>>()
        for (g in gone.toList()) { val need = minOf(2, words(g).size).coerceAtLeast(1)
            val match = came.maxByOrNull { (words(it) intersect words(g)).size }?.takeIf { (words(it) intersect words(g)).size >= need }
            if (match != null) { out += g to match; came.remove(match); gone.remove(g) } }
        gone.forEach { out += it to null }; came.forEach { out += null to it }
        return out
    }

    /** [sources]: notes this one links to, each as it was at the checkpoint (if known) and as it is now. */
    fun of(cp0: Checkpoint, before: Doc?, now: Doc, sources: List<Pair<Doc?, Doc>> = emptyList()): CatchUp {
        val cp = cp0.pageId?.let { id -> now.pageIds.indexOf(id).takeIf { it >= 0 } }?.let { cp0.copy(page = it) } ?: cp0
        val context = Contexts.of(cp, now, sources)
        val stopped0 = Said("You stopped at " + (now.text.takeIf { cp.offset != null && cp.offset in 0..it.length }?.let { t -> val at = cp.offset!!
            val line = t.substring(0, at).substringAfterLast('\n') + t.substring(at).substringBefore('\n'); "“${line.trim().take(80)}”" } ?: "page ${cp.page + 1}") +
            (cp.goal?.let { ". Your goal: $it" } ?: "") + ".", Lead.Place(cp.page, cp.offset))
        val stopped = context.stopped ?: stopped0
        fun next(cp: Checkpoint, now: Doc) = if (cp.goal == null && context.next != null) context.next else next0(cp, now)
        if (before == null) return CatchUp(stopped, context.changed, next(cp, now), if (cp.goal != null) "your goal" else context.signal ?: "your last place", earlier = false, nothingChanged = false, changes = emptyList())
        val ch = changes(before.text, now.text)
        // Mark by mark: one rubbed out and another written leaves the same number of them.
        val inkBefore = before.strokes.map { it.id }.toSet(); val inkNow = now.strokes.map { it.id }.toSet(); val added = (inkNow - inkBefore).size; val removed = (inkBefore - inkNow).size
        fun marks(n: Int) = "$n handwritten mark${if (n == 1) "" else "s"}"
        val inkSaid = if (added + removed == 0) null else Said((if (added > 0 && removed > 0) "${marks(added)} added and $removed removed" else if (added > 0) "${marks(added)} added" else "${marks(removed)} removed") + " since then.", Lead.Place(cp.page, null))
        // An amount that changed is the change that matters most; a difference is given only when what it multiplies is written down.
        val money = ch.firstOrNull { (a, b) -> a != null && b != null && Detail.amounts(a).firstOrNull().let { x -> val y = Detail.amounts(b).firstOrNull(); x != null && y != null && (x.currency != y.currency || x.value.compareTo(y.value) != 0) } }
        val changed = when {
            context.changed != null -> context.changed
            money != null -> {
                val a = Detail.amounts(money.first!!).first(); val b = Detail.amounts(money.second!!).first()
                if (a.currency != b.currency || a.value == b.value) Said("Two amounts differ: ${a} and ${b}. Compare quotes.", Lead.Compare(money.first!!, money.second!!))
                else {
                    val many = times(money.second!!)?.takeIf { it == times(money.first!!) }
                    val base = "The amount changed from $a to $b."
                    if (many != null) { val (count, unit) = many
                        val diff = Amount((b.value - a.value) * BigDecimal(count), b.currency)
                        Said("$base For $count $unit the total ${if (b.value > a.value) "increases" else "falls"} by ${Amount(diff.value.abs(), b.currency)}.", Lead.Sum(listOf("$a → $b", "$count $unit"), diff.toString()))
                    } else Said(base, Lead.Compare(money.first!!, money.second!!))
                }
            }
            ch.isNotEmpty() -> { val (a, b) = ch.first(); Said(if (a != null && b != null) "“${a.take(60)}” now reads “${b.take(60)}”." else if (b != null) "Added: “${b.take(80)}”." else "Removed: “${a!!.take(80)}”.", Lead.Compare(a ?: "", b ?: "")) }
            else -> inkSaid
        }
        val nothing = ch.isEmpty() && inkSaid == null && context.changed == null
        return CatchUp(stopped, changed, next(cp, now), when { cp.goal != null -> "your goal"; context.signal != null -> context.signal; money != null -> "a changed amount"; unchecked.containsMatchIn(now.text) -> "an unticked item"; else -> "your last place" },
            earlier = true, nothingChanged = nothing, changes = ch)
    }

    /** The next step: the person's own goal, else the first unticked item, else back to where they were. */
    private fun next0(cp: Checkpoint, now: Doc): Said {
        cp.goal?.let { return Said("Next: $it", Lead.Place(cp.page, cp.offset)) }
        now.text.lines().firstNotNullOfOrNull { unchecked.find(it) }?.let { m -> return Said("Next: ${m.groupValues[1].trim()}", Lead.Place(cp.page, now.text.indexOf(m.value).takeIf { it >= 0 })) }
        return Said("Resume at your last position.", Lead.Place(cp.page, cp.offset))
    }
}

/**
 * The five kinds of return, each from the note's own material and exact checks, each said only when its evidence is there:
 * a proof resumes at its first step that does not follow, with a hint and never the answer; a paper reopens at its last unanswered margin question,
 * found by page id after pages move; meeting notes show only the open actions with their corrections; a draft shows its sentence beside the source
 * passage that changed under it; a sketch zooms to its last stroke group and says nothing about what it is.
 */
object Contexts {
    data class Found(val stopped: Said? = null, val changed: Said? = null, val next: Said? = null, val signal: String? = null)
    private val end = Regex("[.!?:)”\"\\]]\\s*$")

    fun of(cp: Checkpoint, now: Doc, sources: List<Pair<Doc?, Doc>>): Found =
        proof(now) ?: paper(now) ?: draft(now, sources) ?: meeting(now) ?: sketch(cp, now) ?: Found()

    fun proof(now: Doc): Found? {
        val rows = now.text.lines().withIndex().mapNotNull { (i, l) -> val t = l.trim(); if (!t.contains('=') && !Regex("[<>≤≥]").containsMatchIn(t)) null
            else runCatching { folio.compute.Algebra.read(t) }.getOrNull()?.takeIf { it is folio.compute.Written.Equation || it is folio.compute.Written.Inequality }?.let { Triple(i, t, it) } }
        if (rows.size < 2) return null
        val offset = { i: Int -> now.text.lines().take(i).sumOf { it.length + 1 } }
        // Only a line written directly under another is a step from it, and only in the same letter: two separate problems are not one proof.
        fun letter(w: folio.compute.Written) = (w as? folio.compute.Written.Equation)?.unknown ?: (w as? folio.compute.Written.Inequality)?.unknown
        for (k in 1 until rows.size) { if (rows[k].first != rows[k - 1].first + 1 || letter(rows[k].third) != letter(rows[k - 1].third)) continue
            // A step Folio has no exact way to check is passed over: it is not the first that does not follow.
            val why = (runCatching { folio.compute.Algebra.step(rows[k - 1].third, rows[k].third, tell = false) }.getOrNull() as? folio.compute.Algebra.Step.Wrong)?.why ?: continue
            return Found(Said("You were working on “${rows.first().second}”.", Lead.Place(0, offset(rows.first().first))), null,
                Said("Resume at “${rows[k].second}”: $why", Lead.Place(0, offset(rows[k].first))), "the first step that does not follow") }
        val last = rows.last(); val solved = Regex("^[a-zA-Z]\\s*=\\s*[-−]?[\\d./]+(\\s*(or|,)\\s*[a-zA-Z]?\\s*=?\\s*[-−]?[\\d./]+)*$").matches(last.second)
        if (solved) return null
        val hint = (last.third as? folio.compute.Written.Equation)?.let { runCatching { folio.study.Hints.forEquation(it).firstOrNull() }.getOrNull() } ?: "Write the next step."
        return Found(null, null, Said("Resume after “${last.second}”. Hint: $hint", Lead.Place(0, offset(last.first) + last.second.length)), "an unfinished solution")
    }

    fun paper(now: Doc): Found? {
        if (now.excerpts.isEmpty()) return null
        val q = now.excerpts.lastOrNull { it.comment.trim().endsWith("?") }; val last = now.excerpts.last()
        val stopped = Said("Your last note was on page ${last.page + 1}: “${last.quote.take(70)}”.", Lead.Place(last.page, null))
        return Found(stopped, null, q?.let { Said("Unanswered on page ${it.page + 1}: “${it.comment.trim().take(80)}”", Lead.Place(it.page, null)) }, if (q != null) "an unanswered margin question" else "your last annotation")
    }

    fun meeting(now: Doc): Found? {
        val rows = runCatching { folio.tasks.Checklist.from(now.text) }.getOrDefault(emptyList())
            .filter { it.status == folio.tasks.Status.AGREED || it.status == folio.tasks.Status.PROPOSED || it.status == folio.tasks.Status.UNRESOLVED }
            .filter { r -> r.owner != null || r.change != null || r.due != null || r.sources.any { Regex("\\[ \\]").containsMatchIn(it) } }
        if (rows.size < 2 && rows.none { it.change != null }) return null
        val said = rows.joinToString("; ") { r -> r.action + (r.owner?.let { " ($it)" } ?: "") + (r.change?.let { " · changed: $it" } ?: r.due?.let { " · due $it" } ?: "") }
        return Found(null, null, Said("${rows.size} open action${if (rows.size == 1) "" else "s"}: $said", Lead.Actions(rows.map { it.action })), "open actions")
    }

    fun draft(now: Doc, sources: List<Pair<Doc?, Doc>>): Found? {
        val paras = now.text.split(Regex("\n\\s*\n")).map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("See also") }
        // Prose that stops mid-sentence: a real paragraph, not a list or a heading, ending on a small word or a comma.
        val open = paras.lastOrNull()?.takeIf { p -> val last = p.lines().last().trim()
            !end.containsMatchIn(p) && p.split(Regex("\\s+")).size >= 8 && !Regex("^([-*•]|\\[[ x]\\]|\\d+[.)])").containsMatchIn(last) &&
                Regex("([a-z]{1,12}|,)$").containsMatchIn(last) }
        fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 3 }.toSet()
        for ((was, src) in sources) { if (was == null) continue
            for ((a, b) in CatchUps.changes(was.text, src.text)) { if (a == null || b == null) continue
                val sentence = now.text.split(Regex("(?<=[.!?])\\s+|\\n")).map { it.trim() }.filter { it.isNotEmpty() }
                    .maxByOrNull { (words(it) intersect words(a)).size }?.takeIf { (words(it) intersect words(a)).size >= 2 } ?: continue
                return Found(open?.let { Said("You stopped mid-paragraph: “${it.takeLast(70)}”", Lead.Place(0, now.text.length)) },
                    Said("“${src.title}” changed under your sentence “${sentence.take(60)}”: “${a.take(50)}” now reads “${b.take(50)}”.", Lead.Compare(sentence, b)), null, "a changed source")
            } }
        return open?.let { Found(Said("You stopped mid-paragraph: “${it.takeLast(70)}”", Lead.Place(0, now.text.length))) }
    }

    fun sketch(cp: Checkpoint, now: Doc): Found? {
        val g = cp.group ?: return null; val strokes = now.strokes.filter { it.group == g }
        if (strokes.isEmpty() || strokes.any { it.transcript.isNotBlank() }) return null
        val page = strokes.first().page
        return Found(Said("You were drawing on page ${page + 1}: ${strokes.size} stroke${if (strokes.size == 1) "" else "s"} together.", Lead.Zoom(page, g)), null,
            Said("Go back to that drawing", Lead.Zoom(page, g)), "your last drawing")
    }
}
