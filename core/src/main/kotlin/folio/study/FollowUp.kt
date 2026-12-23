package folio.study

/**
 * A follow-up on cards already made, read without a model: “Make these three cards shorter, keep the formula, change just the second answer.”
 * Cards keep their place and their source lines; only the named fields change; a formula is never cut; each change can be refused on its own; and where
 * the request contradicts itself the person is asked first instead of guessed for.
 */
object FollowUp {
    data class Field(val card: Int, val answer: Boolean) { val label get() = "Card ${card + 1} ${if (answer) "answer" else "question"}" }
    data class Edit(val field: Field, val old: String, val new: String)
    sealed interface Plan
    data class Ask(val question: String, val choices: List<String>) : Plan
    data class Edits(val edits: List<Edit>, val kept: List<String>) : Plan
    data class Unclear(val question: String) : Plan

    /** The cards of a deck note, each block kept whole so its other lines (its source) survive. */
    data class Block(val lines: List<String>) {
        val q get() = lines.indexOfFirst { it.startsWith("Q: ") }; val a get() = lines.indexOfFirst { it.startsWith("A: ") }
        fun get(answer: Boolean) = lines.getOrNull(if (answer) a else q)?.drop(3).orEmpty()
    }
    fun blocks(deck: String): Pair<List<String>, List<Block>> {
        val parts = deck.split(Regex("\n\\s*\n")); val head = parts.takeWhile { p -> p.lines().none { it.startsWith("Q: ") } }
        return head to parts.drop(head.size).map { Block(it.lines()) }.filter { it.q >= 0 && it.a >= 0 }
    }
    fun write(head: List<String>, blocks: List<Block>) = (head + blocks.map { it.lines.joinToString("\n") }).joinToString("\n\n").trimEnd() + "\n"

    private val ordinals = listOf("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth")
    private val formula = Regex("[\\p{L}\\d)\\]]\\s*[=<>≤≥]\\s*[-\\p{L}\\d(√]|\\d\\s*[+\\-×*/^]\\s*\\d|[a-z]\\s*[²³^]")

    /** The request, read into the edits it asks for. [answerOnly] is the person's answer to a question asked before. */
    fun plan(deck: String, request: String, answerOnly: Boolean? = null): Plan {
        val (_, cards) = blocks(deck); val r = request.lowercase()
        if (cards.isEmpty()) return Unclear("This note has no cards to change.")
        val shorter = Regex("\\bshort(er|en)?\\b|\\bbrief\\b|\\bconcise\\b").containsMatchIn(r)
        val keepFormula = Regex("keep (the |my )?(formula|equation|maths|math)").containsMatchIn(r)
        val just = Regex("(?:just|only) (?:the )?(\\w+) (question|answer|card)").find(r)
        val keepAnswers = Regex("keep (the |my )?answers?").containsMatchIn(r)
        if (!shorter && just == null) return Unclear("I can shorten cards and leave chosen ones alone. Say, for example, “make the questions shorter”.")
        val only = just?.let { m -> val n = ordinals.indexOf(m.groupValues[1]).takeIf { it >= 0 } ?: m.groupValues[1].toIntOrNull()?.minus(1)
            ?: return Unclear("Which card is “${m.groupValues[1]}”? Say “the second answer”."); if (n !in cards.indices) return Unclear("There are ${cards.size} cards; there is no card ${n + 1}.")
            n to m.groupValues[2] }
        // “Change just the second answer” keeps every other answer. Shortening all cards would change them: ask, never guess.
        val answersKept = keepAnswers || only?.second == "answer"
        // “Make the questions shorter” names its own scope: nothing to ask.
        val questionsOnly = Regex("questions? (shorter|short)|short(en|er)? (the )?questions?").containsMatchIn(r)
        if (shorter && answersKept && !questionsOnly && answerOnly == null && cards.indices.any { i -> (only == null || i != only.first) && short(cards[i].get(true), keepFormula) != cards[i].get(true) })
            return Ask("Shorten only the question text, and change just the answer you named?", listOf("Questions only, and the named answer", "Cancel"))
        val out = ArrayList<Edit>(); val kept = ArrayList<String>()
        for ((i, c) in cards.withIndex()) for (answer in listOf(false, true)) {
            val f = Field(i, answer); val text = c.get(answer)
            val allowed = when {
                only != null && only.second == "answer" -> if (answer) i == only.first else shorter
                only != null && only.second == "question" -> !answer && i == only.first
                only != null -> i == only.first
                answer && (answersKept || questionsOnly) -> false
                else -> true
            }
            if (!allowed) { kept += f.label; continue }
            val new = short(text, keepFormula)
            if (keepFormula && formula.findAll(text).any { it.value !in new }) { kept += f.label + " (formula)"; continue }
            if (new != text && new.isNotBlank()) out += Edit(f, text, new)
        }
        return Edits(out, kept)
    }

    private val filler = listOf("can you tell me ", "could you explain ", "please ", "in your own words, ", "briefly, ", "basically, ", "which of the following ",
        "what is the name of ", "what do we call ", "according to the notes, ", "in this chapter, ", "as we saw, ")
    /** The same field with filler, asides and trailing explanation removed; a formula stays whole. */
    fun short(text: String, keepFormula: Boolean = true): String {
        var t = text.trim()
        for (f in filler) if (t.lowercase().startsWith(f)) t = t.substring(f.length).replaceFirstChar { it.uppercase() }
        t = t.replace(Regex("\\s*\\((?![^)]*[=<>])[^)]{3,}\\)"), "")                       // asides, not bracketed maths
        // Never at a minus sign: a dash with a number after it is arithmetic.
        val cut = Regex("\\s+(—|–|-|because|which means|so that)\\s+(?![\\d(])|\\s*, which\\s+").find(t)
        if (cut != null && cut.range.first >= 12) { val rest = t.substring(cut.range.first); if (!(keepFormula && formula.containsMatchIn(rest))) t = t.substring(0, cut.range.first).trimEnd(',', ' ') + if (text.trim().endsWith("?")) "?" else "" }
        return t.replace(Regex("\\s{2,}"), " ").trim()
    }

    /** Applies the chosen edits by place, refusing all of them if any field no longer reads as it did when proposed. */
    fun apply(deck: String, edits: List<Edit>): String? {
        val (head, cards) = blocks(deck); val now = cards.map { it.lines.toMutableList() }
        for (e in edits) { val b = cards.getOrNull(e.field.card) ?: return null; if (b.get(e.field.answer) != e.old) return null
            now[e.field.card][if (e.field.answer) b.a else b.q] = (if (e.field.answer) "A: " else "Q: ") + e.new }
        return write(head, now.map { Block(it) })
    }
}
