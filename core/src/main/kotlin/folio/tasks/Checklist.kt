package folio.tasks

/**
 * Make checklist: rows from a messy page with no model. Every field has its evidence in the text: an owner only from an explicit "Name will …" (never from
 * "I", never from a name mentioned nearby), a due day only as written (never turned into a date), a status only from a checkbox or the words used. A
 * question is not a commitment, an instruction not to do something is not a task, and an update links to and corrects what it updates.
 */
enum class Status(val says: String) {
    PROPOSED("To do"), AGREED("Agreed"), COMPLETED("Done"), CANCELLED("Cancelled"), UNRESOLVED("Needs review"), QUESTION("Question, not a task"), PROHIBITED("Not to be done")
}

data class Row(
    val id: String, val action: String, val owner: String? = null, val due: String? = null, val status: Status,
    /** The words each row came from, in order; an update adds its own. */ val sources: List<String>,
    /** What the update changed, said plainly: "due Friday → Monday". */ val change: String? = null,
    /** A ticked or unticked box was written: the status is the person's own. */ val marked: Boolean = false,
)

object Checklist {
    private val days = Regex("\\b(today|tonight|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday|next week|this week|end of (?:the )?(?:day|week|month)|by [^,.;]+|on \\d{1,2}(?:st|nd|rd|th)? \\w+|\\d{4}-\\d{2}-\\d{2}|\\d{1,2}/\\d{1,2}(?:/\\d{2,4})?)\\b", RegexOption.IGNORE_CASE)
    private val commitment = Regex("^([A-Z][\\p{L}'-]+)\\s+(will|is going to|has to|must|should)\\s+(.+)$")
    /** Words that open a sentence where a name could stand, and name nobody. “Name to …” is no owner either: “Introduction to algebra” reads the same. */
    private val nobody = setOf("I", "We", "You", "They", "He", "She", "It", "This", "That", "These", "Those", "There")
    /** “There will be rain on Friday” tells of a day and gives nobody anything to do by it. */
    private val telling = Regex("^(?:there|it|this|that|these|those)\\s+(?:will|is|are|was|were|has|have|must|should)\\b", RegexOption.IGNORE_CASE)
    private val update = Regex("^(?:update|correction|change|changed|now)\\s*[—–:-]+\\s*", RegexOption.IGNORE_CASE)
    private val stop = setOf("the", "a", "an", "it", "this", "that", "them", "to", "of", "and", "instead", "will", "send", "is", "on", "by")

    /** Statements in order: a checkbox starts one, a sentence ends one, a line ends one. */
    fun statements(text: String): List<String> = text.lines().flatMap { line ->
        line.split(Regex("(?=\\[[ xX]\\])|(?<=[.!?])\\s+(?=\\S)")).map { it.trim().trimStart('-', '*', '•', ' ') }.filter { it.isNotBlank() }
    }

    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 2 && it !in stop }.toSet()

    fun from(text: String): List<Row> {
        val rows = ArrayList<Row>(); var n = 0
        fun id() = "r${++n}"
        for (raw in statements(text)) {
            val s = raw.trim()
            // A heading names what follows, and a worked-out sum is a result: neither is something to do.
            if (s.startsWith("#") || Regex("\\d\\s*[×*+÷/−-]\\s*\\S*\\d.*=\\s*\\S*\\d").containsMatchIn(s)) continue
            // A line of maths is working, not a task.
            if (s.any { it in "=<>≤≥" } && runCatching { folio.compute.Algebra.read(s.trimEnd('.')) }.getOrNull().let { it is folio.compute.Written.Equation || it is folio.compute.Written.Inequality || it is folio.compute.Written.Curve }) continue
            val box = Regex("^\\[([ xX])\\]\\s*(.*)$").find(s)
            // What an update says, and the row it updates: the same owner, and a word of the action in common, latest first.
            val told = update.containsMatchIn(s); val body = update.replace(s, "").trimEnd('.'); val due = days.find(body)?.value
            val owner = commitment.find(body)?.groupValues?.get(1)?.takeIf { it !in nobody }
            // “Wood instead of steel” compares two things; with an owner or a day it moves something already agreed.
            val moved = Regex("\\binstead\\b", RegexOption.IGNORE_CASE).containsMatchIn(s) && (owner != null || due != null || !Regex("\\binstead of\\b", RegexOption.IGNORE_CASE).containsMatchIn(s))
            val target = if (!told && !moved) null else rows.indices.reversed().firstOrNull { i -> val r = rows[i]; r.status != Status.QUESTION && r.status != Status.PROHIBITED &&
                (owner == null || r.owner == owner) && (words(r.action).intersect(words(body)).isNotEmpty() || Regex("\\b(it|this|that)\\b").containsMatchIn(body)) }
            when {
                box != null -> {
                    val action = box.groupValues[2].trim().trimEnd('.')
                    rows += Row(id(), action, due = days.find(action)?.value, status = if (box.groupValues[1].isBlank()) Status.PROPOSED else Status.COMPLETED, sources = listOf(s), marked = true)
                }
                s.endsWith("?") -> rows += Row(id(), s, status = Status.QUESTION, sources = listOf(s))
                Regex("^(do not|don't|never|no need to)\\b", RegexOption.IGNORE_CASE).containsMatchIn(s) -> rows += Row(id(), s.trimEnd('.'), status = Status.PROHIBITED, sources = listOf(s))
                told || target != null -> {
                    if (target != null) { val r = rows[target]
                        rows[target] = r.copy(due = due ?: r.due, sources = r.sources + s, change = listOfNotNull(if (due != null && r.due != null && due != r.due) "due ${r.due} → $due" else null).joinToString().ifBlank { "updated" })
                    } else rows += Row(id(), body, owner, due, Status.UNRESOLVED, listOf(s), change = "an update with nothing earlier to update")
                }
                else -> {
                    val c = commitment.find(s.trimEnd('.'))
                    if (c != null && c.groupValues[1] !in nobody) {
                        val rest = c.groupValues[3].trim(); val by = days.find(rest)?.value
                        val action = (if (by != null) rest.replace(by, "").replace(Regex("\\s+"), " ").trim() else rest).trimEnd('.', ',')
                        rows += Row(id(), action, c.groupValues[1], by, Status.AGREED, listOf(s))
                    } else rows += Row(id(), s.trimEnd('.'), due = if (telling.containsMatchIn(s)) null else days.find(s)?.value, status = Status.UNRESOLVED, sources = listOf(s))
                }
            }
        }
        return rows
    }

    /** Written as plain task lines that any notebook keeps: open and done boxes, owner and day as written, and the words each came from. */
    fun write(rows: List<Row>): String = rows.filter { it.status != Status.QUESTION && it.status != Status.PROHIBITED }.joinToString("\n") { r ->
        val box = if (r.status == Status.COMPLETED) "[x]" else if (r.status == Status.CANCELLED) "[-]" else "[ ]"
        "- $box ${r.action}" + listOfNotNull(r.owner?.let { "owner: $it" }, r.due?.let { "due: $it" }, r.change).joinToString("") { " · $it" }
    }

    /** Another run over the same words: rows already kept stay as they were (their status and edits are the person's), new ones are listed as new. */
    fun diff(kept: List<Row>, fresh: List<Row>): Pair<List<Row>, List<Row>> {
        fun key(r: Row) = r.sources.first().lowercase().filter(Char::isLetterOrDigit)
        val have = kept.map(::key).toSet()
        return kept to fresh.filter { key(it) !in have }
    }
}
