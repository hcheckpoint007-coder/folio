package folio.resume

import folio.Doc
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatchUpTest {
    private val was = Doc(id = "t", title = "Trip", text = "Travel budget\nSeaview hotel: ₹4,000 per night for 3 nights\n- [ ] Review the revised total\n")
    private val now = was.copy(text = "Travel budget\nSeaview hotel: ₹4,600 per night for 3 nights\n- [ ] Review the revised total\n")

    /** The brief's example: the quote rose from ₹4,000 to ₹4,600; for three nights the total rises by ₹1,800; next, review the total. */
    @Test fun theBriefsTravelBudget() {
        val c = CatchUps.of(Checkpoint("t", "r1", 3, goal = null), was, now)
        assertEquals("The amount changed from ₹4,000 to ₹4,600. For 3 nights the total increases by ₹1,800.", c.changed?.text)
        val sum = assertIs<Lead.Sum>(c.changed!!.lead); assertEquals("₹1,800", sum.result)
        assertEquals("Next: Review the revised total", c.next?.text)
        assertEquals("a changed amount", c.signal); assertTrue(c.earlier); assertFalse(c.nothingChanged)
    }

    @Test fun noQuantityNoTotalDifferentCurrenciesCompare() {
        val a = Doc(id = "x", text = "Quote ₹4,000"); val b = a.copy(text = "Quote ₹4,600")
        assertEquals("The amount changed from ₹4,000 to ₹4,600.", CatchUps.of(Checkpoint("x", "r"), a, b).changed?.text)
        val c = CatchUps.of(Checkpoint("x", "r"), a, a.copy(text = "Quote $4,600"))
        assertTrue(c.changed!!.text.endsWith("Compare quotes."), c.changed!!.text)
    }

    @Test fun nothingChangedAndNoEarlierRevisionAreDifferentAnswers() {
        val same = CatchUps.of(Checkpoint("t", "r1", goal = "finish the budget"), was, was)
        assertTrue(same.nothingChanged); assertNull(same.changed); assertEquals("Next: finish the budget", same.next?.text); assertEquals("your goal", same.signal)
        val none = CatchUps.of(Checkpoint("t", null), null, now)
        assertFalse(none.earlier); assertFalse(none.nothingChanged); assertNull(none.changed)
    }
}
