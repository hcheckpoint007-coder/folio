package folio.study

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FollowUpTest {
    private val deck = """
        > Made on this tablet from “Physics”, without an AI.

        Q: Can you tell me what Newton's second law says (the one about force)?
        A: F = ma — force equals mass times acceleration, which means heavier things need more force
        From: Physics · “F = ma”

        Q: In your own words, what is the unit of force?
        A: The newton (N) — named after Isaac Newton, who described motion

        Q: Please define velocity.
        A: Speed in a given direction — it has both size and direction
    """.trimIndent()

    @Test fun theContradictionIsAskedAboutFirst() {
        val ask = assertIs<FollowUp.Ask>(FollowUp.plan(deck, "Make these three cards shorter, keep the formula, change just the second answer."))
        assertTrue(ask.question.startsWith("Shorten only the question text"))
    }

    @Test fun questionsShortenTheSecondAnswerChangesTheFormulaStaysAndIdsHold() {
        val plan = assertIs<FollowUp.Edits>(FollowUp.plan(deck, "Make these three cards shorter, keep the formula, change just the second answer.", answerOnly = true))
        val by = plan.edits.associateBy { it.field.label }
        assertEquals("What Newton's second law says?", by.getValue("Card 1 question").new)
        assertEquals("The newton (N)", by.getValue("Card 2 answer").new)
        assertEquals("Speed is distance over time — v = d/t", FollowUp.short("Speed is distance over time — v = d/t"), "a formula after the cut keeps the whole line")
        assertEquals("Speed is distance over time", FollowUp.short("Speed is distance over time — easy to remember"), "without a formula the aside goes")
        assertTrue("Card 1 answer" in plan.kept && "Card 3 answer" in plan.kept, plan.kept.toString())
        // Refuse one edit, keep the rest; the source line and the order stay.
        val chosen = plan.edits.filter { it.field.label != "Card 3 question" }
        val after = FollowUp.apply(deck, chosen)!!
        assertTrue("From: Physics · “F = ma”" in after); assertTrue("Q: Please define velocity." in after)
        assertEquals(3, FollowUp.blocks(after).second.size); assertTrue("A: F = ma — force equals mass" in after)
    }

    @Test fun staleCardsAreRefusedAndUnknownRequestsAsk() {
        val plan = assertIs<FollowUp.Edits>(FollowUp.plan(deck, "make the questions shorter, keep the answers"))
        assertTrue(plan.edits.none { it.field.answer })
        assertNull(FollowUp.apply(deck.replace("Please define velocity.", "Define velocity, my words."), plan.edits))
        assertIs<FollowUp.Unclear>(FollowUp.plan(deck, "make it nicer"))
        assertIs<FollowUp.Unclear>(FollowUp.plan(deck, "change just the ninth answer, shorter"))
    }

    @Test fun aMinusSignIsNotADash() {
        assertEquals("What is the difference 20 - 5 in degrees?", FollowUp.short("What is the difference 20 - 5 in degrees?", keepFormula = false))
    }
}
