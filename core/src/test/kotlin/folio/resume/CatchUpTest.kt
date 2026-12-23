package folio.resume

import folio.Doc
import folio.Stroke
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

    private fun change(a: String, b: String) = Doc(id = "m", text = a).let { CatchUps.of(Checkpoint("m", "r"), it, it.copy(text = b)).changed!! }

    @Test fun onlyAnAmountPerUnitIsMultiplied() {
        // A total is already for the three nights, and a taxi has nothing to do with them.
        for ((a, b, said) in listOf(
            Triple("Total for 3 nights: ₹12,000", "Total for 3 nights: ₹13,800", "The amount changed from ₹12,000 to ₹13,800."),
            Triple("Taxi ₹500\nStaying 3 nights", "Taxi ₹600\nStaying 3 nights", "The amount changed from ₹500 to ₹600."),
            Triple("Hotel ₹4,000 per night\nStaying 3 nights", "Hotel ₹4,600 per night\nStaying 3 nights", "The amount changed from ₹4,000 to ₹4,600."),
            Triple("Hotel ₹4,000 per person for 3 nights", "Hotel ₹4,600 per person for 3 nights", "The amount changed from ₹4,000 to ₹4,600."),
            Triple("Hotel ₹4,000 per night for 3 nights", "Hotel ₹4,600 per night for 4 nights", "The amount changed from ₹4,000 to ₹4,600."),
            Triple("Hotel ₹12,000 for 3 nights, ₹4,000 per night", "Hotel ₹13,800 for 3 nights, ₹4,600 per night", "The amount changed from ₹12,000 to ₹13,800."),
        )) { val c = change(a, b); assertEquals(said, c.text); assertIs<Lead.Compare>(c.lead) }
        assertEquals("The amount changed from ₹200 to ₹250. For 4 people the total increases by ₹200.", change("Lunch ₹200 per person, 4 people", "Lunch ₹250 per person, 4 people").text)
        val less = change("Hotel ₹4,600 a night for three nights", "Hotel ₹4,400 a night for three nights")
        assertEquals("The amount changed from ₹4,600 to ₹4,400. For 3 nights the total falls by ₹600.", less.text); assertEquals("₹-600", assertIs<Lead.Sum>(less.lead).result)
        assertEquals("The amount changed from $1,250.75 to $1,300.50.", change("Desk $1,250.75", "Desk $1,300.50").text)
    }

    @Test fun oneOfTwoEqualLinesAndASwappedStrokeAreChanges() {
        val two = Doc(id = "d", text = "Paid ₹500\nPaid ₹500"); val c = CatchUps.of(Checkpoint("d", "r"), two, two.copy(text = "Paid ₹500"))
        assertFalse(c.nothingChanged); assertEquals("Removed: “Paid ₹500”.", c.changed?.text)
        val ink = Doc(id = "i", strokes = listOf(Stroke(id = "a"), Stroke(id = "b")))
        fun after(vararg id: String) = CatchUps.of(Checkpoint("i", "r"), ink, ink.copy(strokes = id.map { Stroke(id = it) }))
        val swapped = after("a", "c"); assertFalse(swapped.nothingChanged); assertEquals("1 handwritten mark added and 1 removed since then.", swapped.changed?.text)
        assertEquals("2 handwritten marks added since then.", after("a", "b", "c", "d").changed?.text); assertEquals("1 handwritten mark removed since then.", after("a").changed?.text)
        assertEquals("1 handwritten mark added since then.", after("a", "b", "c").changed?.text)
        assertEquals("2 handwritten marks added and 1 removed since then.", after("a", "c", "d").changed?.text); assertEquals("1 handwritten mark added and 2 removed since then.", after("c").changed?.text)
        assertEquals("2 handwritten marks removed since then.", after().changed?.text)
        assertTrue(after("b", "a").nothingChanged); assertTrue(CatchUps.of(Checkpoint("d", "r"), two, two).nothingChanged)
    }

    @Test fun nothingChangedAndNoEarlierRevisionAreDifferentAnswers() {
        val same = CatchUps.of(Checkpoint("t", "r1", goal = "finish the budget"), was, was)
        assertTrue(same.nothingChanged); assertNull(same.changed); assertEquals("Next: finish the budget", same.next?.text); assertEquals("your goal", same.signal)
        val none = CatchUps.of(Checkpoint("t", null), null, now)
        assertFalse(none.earlier); assertFalse(none.nothingChanged); assertNull(none.changed)
    }
}
