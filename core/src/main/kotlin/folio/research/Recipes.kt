package folio.research

import folio.Doc
import folio.Kind

/*
 * A check a person teaches by making one correction. It is a short note in the project, in plain lines that can be read,
 * edited, paused and deleted like any note. It holds data and no instructions: it can name words to look for, or ask for
 * one arithmetic check Folio already knows, and nothing else. It is used only in the project it was approved for.
 */
enum class Op(val words: String) { WORDS("these words appear"), PERCENT("a difference of two percentages is given as a percent") }

data class Recipe(val name: String, val op: Op, val look: List<String>, val say: String, val instead: String, val project: String, val example: String, val except: String, val style: Boolean, val on: Boolean, val id: String = "") {
    val text: String get() = listOf(MARK, "When: ${op.words}", if (op == Op.WORDS) "Look for: ${look.joinToString(" | ")}" else null, "Say: $say", if (instead.isBlank()) null else "Instead: $instead",
        "Only in: $project", "Example: $example", "Not when: $except", "Kind: ${if (style) "a matter of style" else "a check"}", "State: ${if (on) "on" else "paused"}").filterNotNull().joinToString("\n")
    fun note(local: Boolean = false) = Doc(title = "Check · $name", kind = Kind.NOTE, project = project, text = text, tags = listOf(TAG), localOnly = local)
    /** Ready to share without the words it was learned from. */
    fun portable() = copy(example = "", except = "", project = "").text
    companion object {
        const val TAG = "folio-check"
        private const val MARK = "Folio check · v1"
        private const val MOST_WORDS = 12

        /** Null for anything that is not exactly this, so an edited note that no longer makes sense does nothing. */
        fun of(d: Doc): Recipe? {
            if (TAG !in d.tags || d.deleted || d.kind != Kind.NOTE) return null
            val lines = d.text.trim().lines().map { it.trim() }.filter { it.isNotEmpty() }; if (lines.firstOrNull() != MARK) return null
            val known = setOf("When", "Look for", "Say", "Instead", "Only in", "Example", "Not when", "Kind", "State")
            val fields = lines.drop(1).map { l -> l.substringBefore(": ", "").ifEmpty { l.removeSuffix(":") } to l.substringAfter(": ", "") }
            if (fields.any { it.first !in known } || fields.map { it.first }.distinct().size != fields.size) return null
            fun f(k: String) = fields.firstOrNull { it.first == k }?.second?.trim().orEmpty()
            val op = Op.entries.firstOrNull { it.words == f("When") } ?: return null
            val look = f("Look for").split('|').map { it.trim() }.filter { it.isNotEmpty() }
            if (op == Op.WORDS && (look.isEmpty() || look.size > MOST_WORDS || look.any { it.length > 120 }) || f("Say").isBlank() || f("Say").length > 400 || f("State") !in setOf("on", "paused")) return null
            return Recipe(d.title.removePrefix("Check · "), op, look, f("Say"), f("Instead"), f("Only in"), f("Example"), f("Not when"), f("Kind") == "a matter of style", f("State") == "on", d.id)
        }

        /** What a correction suggests, for the person to edit and approve. Nothing is learned from a change they did not mark. */
        fun from(before: String, after: String, project: String, sentence: String): Recipe? {
            val a = before.trim(); val b = after.trim(); if (a.isEmpty() || a == b) return null
            val percent = Regex("""^\d+(?:\.\d+)?\s?(?:%|per ?cent)$""", RegexOption.IGNORE_CASE).matches(a) && Regex("""\bpoints?\b|\bpp\b""", RegexOption.IGNORE_CASE).containsMatchIn(b)
            return if (percent) Recipe("Percent or points", Op.PERCENT, emptyList(), "The difference of two percentages is in percentage points. Say so, or say it is a relative change.", "", project, sentence.trim(), "", false, true)
            else if (a.split(Regex("\\s+")).size > 8) null
            else Recipe("“$a”", Op.WORDS, listOf(a), "You changed this before.", b, project, sentence.trim(), "", true, true)
        }
    }
}

/** A check that spoke up, where, and with which note. [start] and [end] index the draft. */
data class Caught(val recipe: Recipe, val start: Int, val end: Int, val phrase: String)

/** A number is called a change only where the words beside it say so: 58%, 72% and 14% can each be the difference of the other two. */
private val changeAfter = Regex("""^\s*(?:\p{L}+\s+)?(?:gain|increase|rise|improvement|jump|drop|fall|decline|decrease|difference|gap|reduction|higher|lower|more|better|worse|fewer|less)\b""", RegexOption.IGNORE_CASE)
private val changeBefore = Regex("""\b(?:by|(?:gain|increase|rise|improvement|jump|drop|fall|decline|decrease|difference|gap|reduction) (?:of|was|is))\s*$""", RegexOption.IGNORE_CASE)
private val relativeWords = Regex("""\b(?:relative|relatively|proportionally|of the original|as a share of|times as)\b""", RegexOption.IGNORE_CASE)
private val percentage = Regex("""(?<![\p{L}\d.,])(\d+(?:\.\d+)?)\s?(?:%|per ?cent\b)""", RegexOption.IGNORE_CASE)

/** Runs every approved check of the draft's own project over its current words. Nothing is remembered from an earlier run. */
fun caught(draft: Doc, recipes: List<Recipe>): List<Caught> {
    if (draft.kind == Kind.PDF || Recipe.TAG in draft.tags) return emptyList()
    val mine = recipes.filter { it.on && it.project == draft.project }.distinctBy { listOf(it.op, it.look.map(::plainer).toSet()) }; if (mine.isEmpty()) return emptyList()
    val links = folioLinks(draft.text); val code = codeRanges(draft.text)
    fun free(at: Int) = links.none { at in it.start until it.end } && !code.covers(at)
    return mine.flatMap { r -> when (r.op) {
        Op.WORDS -> r.look.flatMap { w ->
            // Whole words, also where a combining vowel sign follows the last letter.
            Regex("""(?<![\p{L}\p{M}\p{N}])${w.trim().split(Regex("\\s+")).joinToString("\\s+") { Regex.escape(it) }}(?![\p{L}\p{M}\p{N}])""", RegexOption.IGNORE_CASE).findAll(draft.text)
                .filter { free(it.range.first) && (r.except.isBlank() || plainer(r.except) !in plainer(draft.text.substring(maxOf(0, it.range.first - 80), minOf(draft.text.length, it.range.last + 81)))) }
                .map { Caught(r, it.range.first, it.range.last + 1, it.value) }.toList()
        }
        Op.PERCENT -> Regex("""[^.!?\n]+(?:[.!?](?=\d)[^.!?\n]*)*[.!?]?""").findAll(draft.text).flatMap { s ->
            val all = percentage.findAll(s.value).filter { free(s.range.first + it.range.first) }.toList(); val n = all.map { java.math.BigDecimal(it.groupValues[1]) }
            if (all.size < 3 || relativeWords.containsMatchIn(s.value) || r.except.isNotBlank() && plainer(r.except) in plainer(s.value)) emptyList() else all.indices.filter { i -> (changeAfter.containsMatchIn(s.value.substring(all[i].range.last + 1)) || changeBefore.containsMatchIn(s.value.substring(0, all[i].range.first))) && n.indices.any { a -> n.indices.any { b -> a != b && a != i && b != i && (n[a] - n[b]).compareTo(n[i]) == 0 } } }
                .map { i -> Caught(r, s.range.first + all[i].range.first, s.range.first + all[i].range.last + 1, all[i].value) }
        }.toList()
    } }.sortedBy { it.start }
}

/** Two checks that send the same words back and forth. Both are shown; neither is chosen. */
fun quarrels(recipes: List<Recipe>): List<Pair<Recipe, Recipe>> = recipes.filter { it.on && it.op == Op.WORDS && it.instead.isNotBlank() }.let { all ->
    all.flatMapIndexed { i, a -> all.drop(i + 1).filter { b -> a.project == b.project && b.look.any { plainer(it) in plainer(a.instead) } && a.look.any { plainer(it) in plainer(b.instead) } }.map { a to it } } }
/** The same check twice, so one can be dropped. */
fun repeats(new: Recipe, recipes: List<Recipe>): Recipe? = recipes.firstOrNull { it.op == new.op && it.project == new.project && it.look.map(::plainer).toSet() == new.look.map(::plainer).toSet() }
