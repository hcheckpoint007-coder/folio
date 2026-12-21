package folio.answer

import folio.compute.Algebra
import folio.compute.Refused
import folio.compute.Written

/**
 * What was deliberately selected, and the three things most worth doing with it. The kind comes from what is already known on this device: typed words,
 * a transcript the person accepted, where it lies. Nothing is guessed from hovering, and handwriting with no words yet is only handwriting until the person
 * says what it is. Every other action stays under More.
 */
enum class Selected(val title: String, val first: List<Act>, val result: String) {
    EQUATION("Equation", listOf(Act.EXPLAIN, Act.SOLVE, Act.GRAPH), "Define symbols, show steps or drag coefficients on a plot"),
    CALCULATION("Calculation", listOf(Act.CHECK_WORK, Act.HINT, Act.MISTAKES), "Locate the first unsupported step without spoiling the answer"),
    PARAGRAPH("Paragraph", listOf(Act.SIMPLIFY, Act.SUMMARIZE, Act.ASK), "A shorter draft beside the original"),
    HANDWRITING("Handwriting", listOf(Act.TO_TEXT, Act.ORGANIZE, Act.EXPLAIN), "Review transcription and keep an editable version beside the ink"),
    PASSAGE("Research passage", listOf(Act.EXPLAIN, Act.EVIDENCE, Act.COMPARE), "Open relevant passages and show agreements and disagreement"),
    ARGUMENT("Argument", listOf(Act.CHECK_REASONING, Act.WEAKNESSES, Act.IMPROVE), "Suggest a targeted revision with supporting evidence"),
    IDEA("New idea", listOf(Act.EXPAND, Act.CHALLENGE, Act.RESEARCH), "Explore alternatives before committing anything"),
    NOTES("Study notes", listOf(Act.TEST_ME, Act.FLASHCARDS, Act.REVISION), "Retrieve first, then explain mistakes and schedule review"),
    TASKS("Tasks and plans", listOf(Act.CHECKLIST, Act.SUMMARIZE, Act.ASK), "Editable rows with who and when only where the page says, kept once");

    companion object {
        /**
         * [text] is what the selection says in words, if anything; [ink] whether it is handwriting; [paper] whether it lies in a PDF. Two or more lines
         * that are each an equation are working to check; one is an equation. Words of reasoning make an argument; a short line without a full stop
         * an idea; long text with several lines or points study notes.
         */
        fun of(text: String, ink: Boolean = false, paper: Boolean = false): Selected {
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) return if (ink) HANDWRITING else PARAGRAPH
            val maths = lines.map { l -> runCatching { Algebra.read(l) }.getOrNull() }
            if (lines.size >= 2 && maths.count { it is Written.Equation || it is Written.Curve } >= 2) return CALCULATION
            if (lines.size == 1 && maths[0] != null && (maths[0] !is Written.Expression || lines[0].any { it in "+-*/^²³−×·" })) return EQUATION
            if (paper) return PASSAGE
            val words = text.split(Regex("\\s+")).count { it.any(Char::isLetter) }
            // Boxes, or someone who will do something: a page of things to do.
            if (Regex("\\[[ xX]\\]").containsMatchIn(text) || Regex("\\b[A-Z][a-z]+ (will|is going to|has to) ").containsMatchIn(text) || Regex("(?i)\\b(to ?do|action items?)\\b").containsMatchIn(text)) return TASKS
            // A short line that starts with an action, like “Pay rent.”: something to do, told apart by its verb, not by how few words it has.
            if (lines.all { l -> l.split(Regex("\\s+")).size <= 12 && l.split(Regex("\\s+")).first().lowercase().trim(',', '.', ':') in actions }) return TASKS
            if (Regex("\\b(because|therefore|so that|thus|hence|it follows|which means|since)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) return ARGUMENT
            if (words >= 60 && (lines.size >= 4 || lines.count { it.startsWith("-") || it.startsWith("•") || it.matches(Regex("\\d+[.)].*")) } >= 2)) return NOTES
            if (words <= 14 && lines.size == 1 && !text.trimEnd().endsWith('.')) return if (ink) HANDWRITING else IDEA
            return if (ink && lines.size == 1 && words < 4) HANDWRITING else PARAGRAPH
        }
        private val actions = setOf("pay", "call", "email", "send", "buy", "book", "order", "renew", "submit", "finish", "print", "post", "pick", "collect", "bring",
            "return", "cancel", "schedule", "remind", "ask", "check", "review", "attach", "file", "fix", "clean", "prepare", "write", "reply", "update", "sign", "pack",
            "visit", "meet", "text", "message", "transfer", "deposit", "refill", "repair", "replace", "confirm", "invite", "register")
        /** Returning to a notebook: offered on request only, never inferred. */
        val returning = listOf(Act.CONTINUE, Act.RECAP, Act.CHANGES)
    }
}

/**
 * One thing to do with a selection. [question] is what Ask Folio is opened with, still to be changed and still unsent; [depth] how far the answer goes.
 * A local one ([local]) is done on this device without a model.
 */
enum class Act(val label: String, val question: String, val depth: Depth = Depth.QUICK, val local: Boolean = false) {
    EXPLAIN("Explain", "Explain this: what each part means and what it says."),
    SOLVE("Solve", "Solve this step by step.", Depth.STEPS, local = true),
    GRAPH("Graph", "Graph this and show what changes as each number changes.", local = true),
    CHECK_WORK("Check my work", "Check my working line by line and point to the first step that does not follow. Do not give the final answer.", Depth.STEPS, local = true),
    HINT("Give a hint", "Give me one hint for the next step, without solving it."),
    MISTAKES("Find mistakes", "Where did I make a mistake? Point to it and say why, without giving the final answer."),
    SIMPLIFY("Simplify", "Rewrite this more simply, keeping its meaning."),
    SUMMARIZE("Summarize", "Summarize this in two or three sentences."),
    ASK("Ask", ""),
    TO_TEXT("Convert to text", "", local = true),
    ORGANIZE("Organize", "Organize this into clear headings and points, keeping every idea."),
    EVIDENCE("Find evidence", "", local = true),
    COMPARE("Compare", "Compare this with my other sources: where do they agree and where do they disagree?"),
    CHECK_REASONING("Check my reasoning", "Check my reasoning: does each step follow from the one before?", Depth.STEPS),
    WEAKNESSES("Find weaknesses", "What are the weakest points of this argument, and what would answer each?"),
    IMPROVE("Improve", "Suggest a targeted revision of this argument and the evidence it would need."),
    EXPAND("Expand", "Expand this idea: what follows from it, and two alternatives worth considering."),
    CHALLENGE("Challenge", "Challenge this idea: what is the strongest case against it?"),
    RESEARCH("Research this", "Research this in my notes and sources, with citations."),
    TEST_ME("Test me", "", local = true),
    CHECKLIST("Make checklist", "", local = true),
    FLASHCARDS("Flashcards", "", local = true),
    REVISION("Quick revision", "Give me a quick revision of this: the key points first, then one question to check I remember."),
    CONTINUE("Continue learning", "Where did I leave off here, and what should I learn next?"),
    RECAP("Quick recap", "Give me a quick recap of this notebook."),
    CHANGES("Review changes", "What changed in this notebook since I was last here?");
}
