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

    @Test fun aNewYearDoesNotTurnTheChangeRound() {
        val v = assertIs<Quotes.Change>(Quotes.compare(hits("28 December 2025: Seaview hotel quoted ₹4,600 per night.", "3 January 2026: Seaview hotel quoted ₹4,000 per night.")))
        assertEquals(BigDecimal("4600"), v.from.amount.value); assertEquals(BigDecimal("-600"), v.perNight.value)
        assertIs<Quotes.Choose>(Quotes.compare(hits("28 December: Seaview hotel quoted ₹4,600 per night.", "3 January 2026: Seaview hotel quoted ₹4,000 per night.")))
        assertIs<Quotes.Choose>(Quotes.compare(hits("Seaview hotel quoted ₹4,600 per night for 2 separate rooms.", "12 March: Seaview hotel quoted ₹4,000 per night.")))
    }

    @Test fun eachAmountOfASentenceHasItsOwnBasis() {
        val one = hits("12 March: Seaview hotel is ₹4,000 per night, ₹12,000 for 3 nights.")
        assertEquals(listOf(Quotes.Basis.NIGHT, Quotes.Basis.STAY), Quotes.of(one).map { it.basis })
        assertIs<Quotes.Choose>(Quotes.compare(one), "one date is no change")
        val v = assertIs<Quotes.Change>(Quotes.compare(one + hits("19 March: Seaview hotel is ₹4,600 per night.")))
        assertEquals(BigDecimal("600"), v.perNight.value); assertEquals(BigDecimal("4600"), v.to.amount.value)
        assertEquals(listOf(Quotes.Basis.NIGHT, Quotes.Basis.DEPOSIT), Quotes.of(hits("Seaview hotel is ₹4,000 per night with a deposit of ₹2,000.")).map { it.basis })
        // The first amount does not say what it is for: that is said, and nothing is compared.
        assertTrue("Not every amount" in assertIs<Quotes.Apart>(Quotes.compare(hits("12 March: Seaview hotel quote went from ₹4,000 to ₹4,600 per night."))).why)
    }

    @Test fun aStayAndItsRoundedNightlyRateAgree() {
        val v = assertIs<Quotes.Change>(Quotes.compare(hits("12 March: Seaview hotel quoted ₹10,000 for 3 nights.", "12 March: Seaview hotel quoted ₹3,333 per night.", "19 March: Seaview hotel quote is ₹4,000 per night."), nights = 3))
        assertEquals(BigDecimal("4000"), v.to.nightly!!.value.setScale(0))
        assertIs<Quotes.Choose>(Quotes.compare(hits("12 March: Seaview hotel quoted ₹10,000 for 3 nights.", "12 March: Seaview hotel quoted ₹3,300 per night.", "19 March: Seaview hotel quote is ₹4,000 per night.")))
    }

    @Test fun aRatePayableInAdvanceIsStillARate() {
        fun basis(t: String) = Quotes.of(hits(t)).map { it.basis }
        assertEquals(listOf(Quotes.Basis.NIGHT), basis("Seaview hotel quote ₹4,000 per night, payable in advance.")); assertEquals(listOf(Quotes.Basis.DEPOSIT), basis("Hotel quote: ₹500 advance for the stay."))
        assertEquals(listOf(Quotes.Basis.DEPOSIT), basis("Hotel quote: pay ₹500 in advance."))
    }
}
