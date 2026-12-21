package folio.find

import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class QuotesTest {
    private fun hits(vararg texts: String) = Detail.search("hotel price quote", texts.mapIndexed { i, t -> Passage("d$i", "Note $i", t) }).hits

    @Test fun oneConfirmedHotelEquivalentRatesThreeNights() {
        val v = assertIs<Quotes.Change>(Quotes.compare(hits("12 March: Seaview hotel quoted ₹4,000 per night.", "19 March: Seaview hotel quote is ₹13,800 for 3 nights."), nights = 3))
        assertEquals(BigDecimal("600"), v.perNight.value); assertEquals(BigDecimal("1800"), v.total!!.value)
    }

    @Test fun twoHotelsAreAChoiceAndNoDelta() {
        val v = assertIs<Quotes.Choose>(Quotes.compare(hits("12 March: Seaview hotel quote ₹4,000 per night.", "13 March: Hilltop hotel quote ₹4,600 per night.")))
        assertTrue("Seaview" in v.why && "Hilltop" in v.why)
    }

    @Test fun aDepositACameraAndAForeignQuoteAreNotRates() {
        val v = Quotes.compare(hits("12 March: Seaview hotel quote ₹4,000 per night.", "Deposit ₹4,000 paid to the hotel.", "The hotel camera is 4K.", "Hotel quote in euros: €50 per night."))
        assertIs<Quotes.Apart>(v); assertTrue("deposit is not a rate" in (v as Quotes.Apart).why && "another currency" in v.why)
    }

    @Test fun anUndatedQuoteWithholdsTheDifferenceAndFileOrderIsIgnored() {
        assertIs<Quotes.Choose>(Quotes.compare(hits("Seaview hotel quote ₹4,000 per night.", "19 March: Seaview hotel quote ₹4,600 per night.")))
        // The newer note tells of the older quote: the written dates decide, not which note came later.
        val v = assertIs<Quotes.Change>(Quotes.compare(hits("19 March: Seaview hotel quote ₹4,600 per night.", "Looking back, on 12 March the Seaview hotel quote was ₹4,000 per night.")))
        assertEquals(BigDecimal("4000"), v.from.amount.value); assertEquals(BigDecimal("600"), v.perNight.value)
    }
}
