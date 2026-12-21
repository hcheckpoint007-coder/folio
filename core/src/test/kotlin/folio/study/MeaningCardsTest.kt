package folio.study

import folio.answer.Selected
import folio.tasks.Checklist
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** v8 B4: what a test claims is what it checks. Masks by span, no answer left showing, and kinds told apart by more than word count. */
class MeaningCardsTest {
    @Test fun twoPointFiveAndTwentyFiveAreMaskedExactly() {
        val (prompt, answer) = Cards.cloze("Mix 2.5 grams with 25 millilitres of water.")!!
        assertEquals("2.5", answer); assertEquals("Mix ____ grams with 25 millilitres of water.", prompt)
    }
    @Test fun aRepeatedNumberNeverShowsTheAnswer() {
        val (prompt, answer) = Cards.cloze("Each of the 25 rooms holds 25 chairs.")!!
        assertEquals("25", answer); assertFalse("25" in prompt, prompt)
    }
    @Test fun mathsAndAShortInstructionAreToldApart() {
        assertEquals(Selected.EQUATION, Selected.of("x + 1 = 3")); assertEquals(Selected.TASKS, Selected.of("Pay rent."))
        val rows = Checklist.from("Pay rent.")
        assertEquals(1, rows.size, rows.toString()); assertTrue("rent" in rows.single().action.lowercase())
        assertTrue(Checklist.from("x + 1 = 3").isEmpty(), "an equation is not a task")
    }
}
