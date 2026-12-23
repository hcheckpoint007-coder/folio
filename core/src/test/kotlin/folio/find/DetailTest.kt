package folio.find

import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DetailTest {
    private val notes = listOf(
        Passage("d1", "Goa trip", "12 March: Seaview hotel quoted ₹4,000 per night. Breakfast included."),
        Passage("d2", "Goa trip, later", "Seaview hotel price changed on 19 March to Rs 4600 per night."),
        Passage("d3", "Camera", "The 4K camera costs more than I thought."),
    )

    /** The brief's example: the original quote, the revised price, each linked, in the order the notes date them. */
    @Test fun theHotelPriceBeforeItChanged() {
        val f = Detail.search("Where did I write the hotel price before it changed?", notes)
        val priced = f.hits.filter { it.amounts.isNotEmpty() }
        assertEquals(setOf("d1", "d2"), priced.map { it.passage.doc }.toSet())
        assertTrue(f.disagree)
        val order = assertNotNull(f.ordered); assertEquals(listOf("d1", "d2"), order.map { it.passage.doc })
        assertEquals("₹4,000", order[0].amounts.single().toString()); assertEquals("₹4,600", order[1].amounts.single().toString())
    }

    @Test fun fourKIsShownAsAnInterpretationOnlyWhereTheCurrencyIsKnown() {
        assertEquals(listOf("4k → ₹4,000"), Detail.search("4k hotel", notes).interpretations)
        assertTrue(Detail.search("4K camera", notes).interpretations.isEmpty())
        assertTrue(Detail.search("4k hotel", listOf(Passage("x", "x", "No prices here."))).interpretations.isEmpty())
    }

    @Test fun noDateMeansNoOrderAndABareNumberIsNotAPrice() {
        val f = Detail.search("hotel price", listOf(Passage("a", "a", "Hotel price ₹4,000."), Passage("b", "b", "Hotel price ₹4,600.")))
        assertTrue(f.disagree); assertNull(f.ordered)
        assertTrue(Detail.amounts("Room 4000 on floor 3").isEmpty())
        assertEquals(BigDecimal("2.5"), Detail.amounts("$2.50 each").single().value.stripTrailingZeros())
    }

    @Test fun theYearDecidesTheOrderAndANumberBesideAWordIsNoDate() {
        fun order(vararg t: String) = Detail.search("hotel", t.mapIndexed { i, x -> Passage("d$i", "n", x) }).ordered?.map { it.passage.doc }
        assertEquals(listOf("d1", "d0"), order("3 January 2026: Seaview hotel quoted ₹4,000 per night.", "28 December 2025: Seaview hotel quoted ₹4,600 per night."))
        assertEquals(listOf("d1", "d0"), order("Jan 3, 2026: hotel ₹4,000.", "2025-12-28: hotel ₹4,600."))
        assertEquals(listOf("d1", "d0"), order("19 March: hotel ₹4,600.", "12 March: hotel ₹4,000."))
        assertNull(order("3 January: hotel ₹4,000.", "28 December: hotel ₹4,600."), "with no year either could be first")
        assertNull(order("3 January 2026: hotel ₹4,000.", "28 December: hotel ₹4,600."), "one year does not place the other")
        for (t in listOf("2 separate rooms", "5 marks", "market 10", "marked 12", "only 2 may come", "10 decided")) assertNull(Detail.dayOf(t), t)
        assertEquals(Detail.Day(null, 5, 2), Detail.dayOf("on 2 May we go")); assertEquals(Detail.Day(2025, 9, 1), Detail.dayOf("1st Sept 2025")); assertEquals(Detail.Day(2025, 12, 28), Detail.dayOf("28 Dec ’25"))
    }

    private fun read(t: String) = Detail.amounts(t).map { it.toString() }

    @Test fun decimalsAfterThousandsAndIndianGroupingAreReadExactly() {
        assertEquals(listOf("$1,250.75"), read("The desk is $1,250.75 now.")); assertEquals(listOf("₹4,000.50"), read("₹4,000.50 per night"))
        assertEquals(BigDecimal("1250000"), Detail.amounts("₹12,50,000 for the flat").single().value); assertEquals(BigDecimal("100000"), Detail.amounts("₹1,00,000").single().value)
        assertEquals(listOf("₹200,000", "₹15,000,000"), read("₹2 lakh now, ₹1.5 crore later")); assertEquals(listOf("₹4,000"), read("Rs. 4k a night"))
        // Near misses that read as before.
        assertEquals(listOf("₹4,000", "₹4,600"), read("₹4,000, then Rs 4600.")); assertEquals(listOf("$2.50"), read("$2.50 each")); assertEquals(listOf("€50"), read("50 eur"))
    }

    @Test fun anAmountThatReadsTwoWaysIsLeftOutAndNotGuessed() {
        for (t in listOf("€12,50 each", "€1.200 rent", "€1,5", "€1.200,50", "€1 200", "$5m")) assertTrue(Detail.amounts(t).isEmpty(), "$t -> ${read(t)}")
        assertTrue(Detail.amounts("I ran 5k before breakfast").isEmpty(), "a distance is not a price")
        // The same amount written with and without its paise is no disagreement.
        assertTrue(!Detail.search("hotel price", listOf(Passage("a", "a", "Hotel price ₹4,000."), Passage("b", "b", "Hotel price ₹4,000.00."))).disagree)
    }
}
