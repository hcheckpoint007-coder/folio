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
}
