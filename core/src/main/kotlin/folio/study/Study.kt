package folio.study

import folio.compute.Algebra
import folio.compute.Exact
import folio.compute.Refused
import folio.compute.Written

/**
 * Flashcards and Test me made on this device from what the person selected, with no model. Every card and every right answer is a piece of their own
 * text or a result of exact arithmetic, and says where it came from; nothing is made up. Answers are checked by rules, and say so.
 */
data class From(val doc: String, val title: String, val quote: String)

data class Card(val front: String, val back: String, val from: From? = null, val kind: Kind = Kind.MANUAL) {
    enum class Kind { CLOZE, DEFINITION, MATHS, MANUAL, MODEL }
    /** The same card whatever its source line says. */
    val key get() = front.lowercase().filter(Char::isLetterOrDigit).hashCode().toString(36) + front.length.toString(36)
}

object Words {
    private val small = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen",
        "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty")
    private val stop = setOf("the", "a", "an", "and", "or", "of", "to", "in", "on", "at", "for", "with", "by", "is", "are", "was", "were", "be", "been", "it", "its",
        "this", "that", "these", "those", "as", "from", "per", "each", "every", "than", "then", "there", "their", "they", "which", "who", "what", "when", "where",
        "how", "not", "no", "but", "so", "if", "into", "about", "over", "under", "after", "before", "more", "most", "less", "very", "can", "may", "will", "has", "have", "had")
    fun number(w: String): Long? = w.lowercase().trim().let { t -> t.toLongOrNull() ?: small.indexOf(t).takeIf { it >= 0 }?.toLong() }
    fun isNumber(w: String) = number(w) != null || w.toBigDecimalOrNull() != null
    fun isStop(w: String) = w.lowercase() in stop
    /** Lower case, no punctuation, numbers as digits, a final plural s dropped: "Three visits." and "3 visit" agree. */
    /** Words, numbers with their sign, and the signs of arithmetic, so that −5 is not 5 and 2 + 3 is not 2 − 3. */
    fun plain(s: String): String = Regex("[-+]?\\d+(?:\\.\\d+)?|\\p{L}+|[-+*/=<>]").findAll(s.lowercase().replace('−', '-').replace('×', '*'))
        .map { it.value }.joinToString(" ") { t -> t.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() ?: number(t)?.toString() ?: if (t.length > 3 && t.endsWith("s") && !t.endsWith("ss")) t.dropLast(1) else t }
    fun same(expected: String, given: String) = plain(expected).isNotEmpty() && plain(expected) == plain(given)
}

object Cards {
    /** Sentences of words, one per line or per full stop: a line of maths is not a sentence. */
    fun sentences(text: String): List<String> = text.lines().flatMap { it.split(Regex("(?<=[.!?])\\s+")) }.map { it.trim() }
        .filter { it.split(' ').size in 4..40 && it.split(' ').count { w -> w.count(Char::isLetter) > 1 } >= 3 }

    /** The one word or number in a sentence most worth remembering: a number first, then a name, then the longest uncommon word. */
    fun target(sentence: String): String? {
        val words = sentence.split(Regex("\\s+")).map { it.trim(',', '.', ';', ':', '!', '?', '“', '”', '"', '(', ')') }.filter { it.isNotBlank() }
        words.firstOrNull { Words.isNumber(it) }?.let { return it }
        words.drop(1).firstOrNull { it.first().isUpperCase() && it.length > 2 && !Words.isStop(it) }?.let { return it }
        return words.filter { it.length >= 6 && !Words.isStop(it) && it.all(Char::isLetter) }.maxByOrNull { it.length }
    }
    fun cloze(sentence: String): Pair<String, String>? {
        val t = target(sentence) ?: return null
        // The word itself, never a piece of a longer number such as the 2 in 2.5.
        val token = Regex("(?<![\\p{L}\\p{N}.])${Regex.escape(t)}(?![\\p{L}\\p{N}]|\\.\\d)")
        if (token.find(sentence) == null) return null
        // Every place the same token stands is blanked, so a repeated number never gives the answer away.
        return token.replace(sentence, "____") to t
    }
    private val definition = Regex("""^\s*([A-Z][\p{L}\p{N}' -]{1,40}?)\s+(is|are|means|refers to)\s+(.{6,200}?)[.!]?\s*$""")
    private val colon = Regex("""^\s*([\p{L}][\p{L}\p{N}' -]{1,40}):\s+(.{4,200})$""")
    private val labels = setOf("question", "answer", "q", "a", "note", "notes", "example", "hint", "task", "todo", "source", "from", "date", "title")
    fun definitions(text: String): List<Pair<String, String>> = text.lines().mapNotNull { l ->
        colon.find(l)?.takeIf { it.groupValues[1].trim().lowercase() !in labels && !it.groupValues[2].trim().endsWith("?") }?.let { "What is ${it.groupValues[1].trim()}?" to it.groupValues[2].trim() }
    } + sentences(text).mapNotNull { s -> definition.find(s)?.let { m -> val term = m.groupValues[1].trim(); if (term.split(' ').size > 5) null
        else "${if (m.groupValues[2] == "are") "What are" else if (m.groupValues[2] == "is") "What is" else "What does"} $term${if (m.groupValues[2] == "means" || m.groupValues[2] == "refers to") " mean" else ""}?" to m.groupValues[3].trim() } }

    /** Cards for written maths: an expression to simplify, an equation to solve. Their backs are exact results. */
    /** Each is (question, exact answer, the line of the note it came from). */
    fun maths(text: String): List<Triple<String, String, String>> = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { l ->
        when (val w = runCatching { Algebra.read(l) }.getOrNull()) {
            is Written.Expression -> Algebra.factor(w.p)?.let { Triple("Factor ${w.p.written()}", it, l) }
            is Written.Equation -> (runCatching { Algebra.solve(w.left, w.right) }.getOrNull() as? Algebra.Solution.Values)?.let { s -> Triple("Solve $l", s.x.joinToString(" or ") { "${w.unknown} = $it" }, l) }
            is Written.Curve -> runCatching { Algebra.study(w.p) }.getOrNull()?.vertex?.let { (x, y) -> Triple("Where is the turning point of $l?", "($x, $y)", l) }
            is Written.Inequality -> runCatching { Triple("For which ${w.unknown} is $l?", Algebra.describe(Algebra.solve(w), w.unknown), l) }.getOrNull()
            null -> null
        }
    }

    fun from(text: String, doc: String, title: String, most: Int = 20): List<Card> {
        val out = ArrayList<Card>()
        for ((q, a, line) in maths(text)) out += Card(q, a, From(doc, title, line), Card.Kind.MATHS)
        for ((q, a) in definitions(text)) out += Card(q, a, From(doc, title, a), Card.Kind.DEFINITION)
        for (s in sentences(text)) cloze(s)?.let { (q, a) -> out += Card(q, a, From(doc, title, s), Card.Kind.CLOZE) }
        return out.distinctBy { it.key }.take(most)
    }

    /** Saved as an ordinary draft: Q, A and where it came from. Older readers take the From line as part of the answer, so nothing is lost. */
    fun write(cards: List<Card>) = cards.joinToString("\n\n") { c -> "Q: ${c.front}\nA: ${c.back}" + (c.from?.let { "\nFrom: ${it.title} · “${it.quote.take(240)}”" } ?: "") }
}

/** One question of Test me. Its answer is from the selection or exact arithmetic; [explain] says which. */
data class Question(val kind: Kind, val prompt: String, val answer: String, val options: List<String> = emptyList(), val hints: List<String>, val explain: String,
                    val from: From? = null, val equation: String? = null) {
    enum class Kind { SHORT, CHOICE, WORKING }
    val key get() = prompt.lowercase().filter(Char::isLetterOrDigit).hashCode().toString(36)
}

enum class Level { EASY, MEDIUM, HARD }

object TestMe {
    fun make(text: String, doc: String, title: String, level: Level, most: Int = 8): List<Question> {
        val out = ArrayList<Question>()
        val sentences = Cards.sentences(text)
        val targets = sentences.mapNotNull(Cards::target)
        for (l in text.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
            val w = runCatching { Algebra.read(l) }.getOrNull() as? Written.Equation ?: continue
            val s = runCatching { Algebra.solve(w.left, w.right) }.getOrNull() as? Algebra.Solution.Values ?: continue
            out += Question(Question.Kind.WORKING, "Solve $l. Write each step on its own line, ending with ${w.unknown} = …", s.x.joinToString(" or ") { "${w.unknown} = $it" },
                hints = Hints.forEquation(w), explain = "Worked on this tablet: " + Hints.steps(w).joinToString(", then "), from = From(doc, title, l), equation = l)
        }
        for (s in sentences) {
            val (blanked, answer) = Cards.cloze(s) ?: continue
            val pool = (targets.filter { !Words.same(it, answer) && Words.isNumber(it) == Words.isNumber(answer) } + near(answer)).distinctBy { Words.plain(it) }
            val wanted = if (level == Level.EASY) 2 else 3
            val explain = "From your note: “$s”"
            val hints = listOf(if (Words.isNumber(answer)) "It is a number." else "It starts with “${answer.first()}” and has ${answer.length} letters.", "The sentence is about: " + s.split(' ').map { it.trim(',', '.', ';', ':', '!', '?', '“', '”', '"', '(', ')') }.filter { it.isNotBlank() && !Words.isStop(it) && !Words.same(it, answer) && !it.contains(answer, ignoreCase = true) }.take(3).joinToString(", "))
            out += if (level != Level.HARD && pool.size >= wanted) {
                val options = (pool.take(wanted) + answer).sortedBy { Words.plain(it) }
                Question(Question.Kind.CHOICE, blanked, answer, options, hints, explain, From(doc, title, s))
            } else Question(Question.Kind.SHORT, blanked, answer, hints = hints, explain = explain, from = From(doc, title, s))
        }
        return out.distinctBy { it.key }.take(most)
    }
    /** Wrong options for a number when the selection holds too few others: the numbers either side. They are only ever offered as wrong. */
    private fun near(answer: String): List<String> = Words.number(answer)?.let { n -> listOf(n + 1, n - 1, n * 2).filter { it >= 0 && it != n }.map { it.toString() } } ?: emptyList()

    sealed class Mark { object Right : Mark(); data class Wrong(val why: String) : Mark(); data class Step(val line: Int, val why: String) : Mark()
        /** Folio cannot tell: neither right nor wrong, and no try. */ data class Open(val why: String) : Mark() }

    /** Marked by rules on this device: the same words or number, or for working, each line following from the one before and the last giving the answer. */
    fun mark(q: Question, given: String): Mark = when (q.kind) {
        Question.Kind.SHORT, Question.Kind.CHOICE -> if (Words.same(q.answer, given)) Mark.Right else Mark.Wrong("The note says “${q.answer}”.")
        Question.Kind.WORKING -> run {
            val written = given.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (written.isEmpty()) return@run Mark.Wrong("Write your working first, one step on each line.")
            // A last line with several roots, such as x = −1 or x = 1, is marked against the set of solutions.
            val last = written.last()
            if (Regex("\\bor\\b").containsMatchIn(last)) {
                val asked = runCatching { Algebra.read(q.equation!!) }.getOrNull() as? Written.Equation
                val want = asked?.let { w -> (runCatching { Algebra.solve(w.left, w.right) }.getOrNull() as? Algebra.Solution.Values)?.x?.toSet() }
                val got = last.split(Regex("\\bor\\b")).mapNotNull { part -> (runCatching { Algebra.read(if ('=' in part) part.trim() else "${asked?.unknown ?: "x"} = ${part.trim()}") }.getOrNull() as? Written.Equation)?.let { e -> (runCatching { Algebra.solve(e.left, e.right) }.getOrNull() as? Algebra.Solution.Values)?.x?.singleOrNull() } }.toSet()
                val before = written.dropLast(1)
                val earlier = if (before.isEmpty()) null else mark(q, before.joinToString("\n")).takeIf { it is Mark.Step || it is Mark.Open || it is Mark.Wrong && !it.why.startsWith("Every line follows") }
                if (earlier != null) return@run earlier
                return@run if (want != null && got == want) Mark.Right else Mark.Wrong("Those values are not exactly the solutions. Put each back into ${q.equation} to check.")
            }
            val lines = listOf(q.equation!!) + written
            val read = lines.map { runCatching { Algebra.read(it) }.getOrElse { e -> return Mark.Wrong((e as? Refused)?.why ?: "“$it” could not be read.") } }
            // A step that is wrong is said first; one Folio cannot check is said as that, and is neither wrong nor right.
            var bad: Mark? = null; var unsure: Mark? = null
            for (i in 1 until read.size) when (val s = runCatching { Algebra.step(read[i - 1], read[i]) }.getOrElse { e -> Algebra.Step.Unsure((e as? Refused)?.why ?: "It could not be checked.") }) {
                Algebra.Step.Follows -> {}
                is Algebra.Step.Wrong -> { bad = Mark.Step(i, s.why); break }
                is Algebra.Step.Unsure -> if (unsure == null) unsure = Mark.Open("Folio cannot tell whether line $i follows. ${s.why}") }
            bad ?: unsure ?: run {
                val last = read.last() as? Written.Equation
                val ends = last != null && last.left.degree == 1 && last.right.degree <= 0 && last.left[1] == Exact.ONE && last.left[0].isZero
                if (ends) Mark.Right else Mark.Wrong("Every line follows; finish with ${q.answer.substringBefore(" =")} = … on its own.")
            }
        }
    }
}

object Hints {
    /** From a nudge to the first step to the answer, never the answer first. */
    fun forEquation(w: Written.Equation): List<String> {
        val bracket = '(' in w.text
        val first = if (bracket) "Expand the brackets first." else if (w.left.degree >= 2 || w.right.degree >= 2) "Bring everything to one side, then factor." else "Collect the ${w.unknown} terms on one side and the numbers on the other."
        val expanded = "${w.left.written(w.unknown)} = ${w.right.written(w.unknown)}"
        return listOfNotNull(first, if (bracket) "Expanded, it reads $expanded." else null, "Check your answer by putting it back into ${w.text}.")
    }
    /** The working, line by line, for an equation of the first or second degree. */
    fun steps(w: Written.Equation): List<String> {
        val n = w.unknown; val p = w.left - w.right
        return when (p.degree) {
            1 -> { val a = p[1]; val c = -p[0]; listOf("${w.left.written(n)} = ${w.right.written(n)}", "${folio.compute.Poly(listOf(Exact.ZERO, a)).written(n)} = $c", "$n = ${c / a}") }
            2 -> listOf("${p.written(n)} = 0") + (Algebra.factor(p)?.let { listOf("$it = 0") } ?: emptyList()) +
                ((Algebra.solve(w.left, w.right) as? Algebra.Solution.Values)?.let { s -> listOf(s.x.joinToString(" or ") { "$n = $it" }) } ?: listOf("the roots are not fractions"))
            else -> listOf(w.text)
        }
    }
}

/**
 * Teaching that goes past recall: a different hint after each wrong try, and a new question that uses the fact rather than repeats it. A transfer
 * question is made only where the fact itself allows exact working (a rate), never invented.
 */
object Transfer {
    private val rate = Regex("(\\d+(?:\\.\\d+)?|one|two|three|four|five|six|seven|eight|nine|ten)\\s+([\\p{L}]+(?:\\s[\\p{L}]+)?)\\s+(?:per|a|each)\\s+(minute|hour|day|week)", RegexOption.IGNORE_CASE)
    private val small = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")
    /** A new question from a rate in [sentence]: the same rate over a different span, with its exact answer. */
    fun of(sentence: String, span: Int = 4): Pair<String, String>? = rate.find(sentence)?.let { m ->
        val n = m.groupValues[1].toBigDecimalOrNull() ?: small.indexOf(m.groupValues[1].lowercase()).takeIf { it >= 0 }?.toBigDecimal() ?: return null
        "At that rate, how many ${m.groupValues[2]} in $span ${m.groupValues[3]}s?" to (n * span.toBigDecimal()).stripTrailingZeros().toPlainString() }
    /** The hint after the [tries]-th wrong answer: each one different, none the answer itself. */
    fun hint(answer: String, tries: Int): String = when (tries) {
        1 -> "It starts with “${answer.first()}”."
        2 -> "${answer.length} letters: ${answer.first()} " + List(answer.length - 1) { "_" }.joinToString(" ")
        else -> "Read the sentence again; the word is right there."
    }
}
