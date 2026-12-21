package folio.answer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SelectedTest {
    @Test fun eachKindOffersItsThreeFirstActions() {
        assertEquals(Selected.EQUATION, Selected.of("y = x² + 2x + 1"))
        assertEquals(listOf("Explain", "Solve", "Graph"), Selected.EQUATION.first.map { it.label })
        assertEquals(Selected.EQUATION, Selected.of("x^2 + 2x + 1"))
        assertEquals(Selected.CALCULATION, Selected.of("2(x + 3) = 10\n2x + 3 = 10"))
        assertEquals(listOf("Check my work", "Give a hint", "Find mistakes"), Selected.CALCULATION.first.map { it.label })
        assertEquals(Selected.PASSAGE, Selected.of("The feeder receives three visits per minute.", paper = true))
        assertEquals(Selected.ARGUMENT, Selected.of("Visits rose because the feeder moved, so the rate is not constant."))
        assertEquals(Selected.IDEA, Selected.of("A feeder that counts its own visitors"))
        assertEquals(Selected.HANDWRITING, Selected.of("", ink = true))
        assertEquals(Selected.HANDWRITING, Selected.of("Three visits per minute", ink = true))
        assertEquals(Selected.PARAGRAPH, Selected.of("The feeder receives three visits per minute. Most come in the morning."))
        val notes = (1..6).joinToString("\n") { "- Point $it about spaced practice and how often to review the cards this week." }
        assertEquals(Selected.NOTES, Selected.of(notes))
        assertEquals(Selected.TASKS, Selected.of("Mira will send the draft Friday. [ ] Attach the budget."))
        assertEquals(listOf("Make checklist", "Summarize", "Ask"), Selected.TASKS.first.map { it.label })
        for (k in Selected.entries) assertEquals(3, k.first.size, "$k")
    }

    @Test fun aNumberAloneOrWordsAreNotAnEquation() {
        assertEquals(Selected.IDEA, Selected.of("18"))
        assertEquals(Selected.IDEA, Selected.of("hello"))
    }

    @Test fun localActionsNeedNoQuestionAndAskedOnesHaveOne() {
        for (a in Act.entries) if (!a.local && a != Act.ASK) assertTrue(a.question.isNotBlank(), "$a")
        assertEquals(Depth.STEPS, Act.SOLVE.depth)
    }
}
