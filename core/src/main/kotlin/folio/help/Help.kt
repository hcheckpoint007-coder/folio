package folio.help

/**
 * Help that answers, for every feature, the three questions a person has: what does this do, when would I use it, what will change if I tap. Also whether
 * it needs an AI and whether it can cost money, and which Learn Folio lesson shows it. Searchable on the device, in plain words.
 */
data class Topic(
    val name: String, val does: String, val when_: String, val changes: String,
    /** Works with no model and no network. */ val offline: Boolean,
    /** Can cost money: only when an AI account that bills is chosen. */ val mayCost: Boolean,
    /** The Learn Folio lesson that shows it, 0 to 7, or null. */ val lesson: Int? = null,
    val words: List<String> = emptyList(),
)

object Help {
    val topics = listOf(
        Topic("Write and erase", "Writes with the pen you choose on the shelf and erases with the eraser.", "Any time you write.", "Ink appears on the page; Undo takes back the last change.", true, false, 0, listOf("pen", "pencil", "marker", "highlighter", "eraser", "undo", "shelf")),
        Topic("Select with the lasso", "Draws around writing to select it.", "When you want to do something with part of the page.", "Three actions for what you selected appear, and More.", true, false, 1, listOf("lasso", "circle", "select", "selection")),
        Topic("Solve", "Works out an equation or a comparison exactly, with fractions, on this tablet.", "When you have written an equation such as 2(x + 3) = 10 or 2x + 3 < 7.", "A panel shows what was read, which you can correct, and the answer with a check.", true, false, 1, listOf("equation", "maths", "math", "algebra", "inequality", "solve")),
        Topic("Graph", "Draws y = … and lets you drag its numbers.", "To see how a curve changes, its roots and its turning point.", "A graph opens beside the page; nothing on the page changes.", true, false, 1, listOf("plot", "curve", "parabola", "graph")),
        Topic("Check my work", "Finds the first line of working that does not follow from the one before, without giving the answer.", "After working through a problem by hand.", "It names the line and why; your working is not changed.", true, false, 3, listOf("mistake", "working", "steps", "check")),
        Topic("Find in my notes", "Finds the exact lines in your notes and papers that match a question.", "When you remember writing something but not where.", "Matching lines open and are highlighted. Nothing is sent.", true, false, 2, listOf("search", "find", "retrieval", "notes")),
        Topic("Flashcards", "Makes cards from your own words: fill-in-the-blank, definitions and maths, each with where it came from.", "Before an exam, or to keep something you will need again.", "You can change, delete or add cards, study now, or save a deck that comes back when due.", true, false, 6, listOf("cards", "deck", "spaced", "repetition", "revise", "memorise")),
        Topic("Test me", "Asks questions from what you selected, with hints, explanations and a second try, marked by rules on this tablet.", "To find out what you really remember.", "Questions open in a panel; your notes do not change. Results are kept on this tablet.", true, false, 6, listOf("quiz", "test", "questions", "exam", "practice")),
        Topic("Ask Folio", "Asks about what you selected. It looks in your own notes first; an AI answers only if you have connected one and press Send.", "When you want something explained.", "An answer appears beside the page as sections you can edit, keep once, or undo.", false, true, 1, listOf("ai", "ask", "explain", "question", "answer")),
        Topic("Quick answer, Step by step, Deep explanation", "How far an explanation goes.", "Quick for a reminder, Step by step to follow working, Deep to understand why.", "Only which answer you will get; nothing is asked until you press the button.", false, true, null, listOf("depth", "level", "detail")),
        Topic("Research this", "Answers from your own library, with links to the pages it used.", "When the answer should come from what you have read.", "An answer with numbered sources appears; each opens its passage.", false, true, 4, listOf("sources", "citations", "library", "research")),
        Topic("Check my sources", "Checks whether each quoted passage supports the sentence that cites it.", "Before handing in writing with citations.", "Each citation is marked; nothing is changed.", false, true, 4, listOf("citation", "sources", "evidence")),
        Topic("AI connections", "Where an answer can come from and what it can cost: on this device, your Mac, or an account you sign in to.", "Before using an AI for the first time.", "Nothing is connected until you choose. Never spend additional money is on until you turn it off.", true, false, 7, listOf("account", "provider", "claude", "gemini", "chatgpt", "openrouter", "cost", "money", "billing", "subscription")),
        Topic("Never spend additional money", "Keeps back every route that may cost money, including unknown costs and paid web search.", "Always, unless you have chosen to pay for a service.", "Only routes that certainly cost nothing extra are offered.", true, false, 7, listOf("spend", "money", "cost", "free", "billing")),
        Topic("Learn Folio", "Eight short lessons on a practice notebook that cannot touch your notes.", "When you start, or whenever you want to see a feature work.", "A practice notebook opens; leaving it changes nothing in your library.", true, false, null, listOf("tutorial", "lessons", "help", "learn", "practice")),
    )

    /** Topics whose words match every word of the search, best first. An empty search lists them all. */
    fun search(query: String): List<Topic> {
        val terms = query.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 }
        if (terms.isEmpty()) return topics
        fun text(t: Topic) = (listOf(t.name, t.does, t.when_, t.changes) + t.words).joinToString(" ").lowercase()
        fun score(t: Topic) = terms.sumOf { w -> (if (w in t.name.lowercase()) 3 else 0) + (if (t.words.any { it.startsWith(w) }) 2 else 0) + (if (w in text(t)) 1 else 0) }
        return topics.filter { t -> terms.all { w -> w in text(t) || t.words.any { it.startsWith(w) } } }.sortedByDescending(::score)
    }
}
