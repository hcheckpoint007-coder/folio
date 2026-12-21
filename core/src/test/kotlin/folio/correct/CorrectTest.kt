package folio.correct

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CorrectTest {
    private val page = "Print 15 copies at ₹8 each\nRoom 15"
    private val q = Quantities.of(page).first { it.line == 0 && it.value == "15" }
    private val a = Anchor("note", q.key, "15")
    private val total = Totals.find(page.lines()[0])!!
    private val note = page + "\n" + total.line + "\n- [ ] Print 15 copies"
    private val cards = "Q: How many copies are printed?\nA: 15"
    private val slides = "# Printing\n- Print 15 copies at ₹8 each"
    private val uses = listOf(
        Use("task", a, "note", "- [ ] Print 15 copies", "Print 15 copies", How.COPY, "Checklist row"),
        Use("sum", a, "note", total.line, total.field, How.PRODUCT, "Total", factor = "8", currency = "₹"),
        Use("card", a, "cards", "A: 15", "A: 15", How.REVIEW, "Practice card"),
        Use("slide", a, "slides", "- Print 15 copies at ₹8 each", "Print 15 copies at ₹8 each", How.REVIEW, "Slide"),
    )

    @Test fun theWalkthroughFindsFourUsesAndTheRoomStays() {
        assertEquals("Total for copies: 15 × ₹8 = ₹120", total.line)
        val plan = Ripple.plan(a, "12", uses)
        assertEquals(4, plan.changes.size); assertFalse(plan.cycle)
        val sum = plan.changes.single { it.use.id == "sum" }
        assertEquals("12 × ₹8 = ₹96", sum.newField); assertTrue("₹120 → ₹96, ₹24 less" in sum.reason, sum.reason)
        assertEquals(2, plan.changes.count { it.needsReview })
        // The source line changes by span; the room, and the price on the same line, do not.
        val fixed = Quantities.retext(note, q.key, "12")!!
        assertEquals("Print 12 copies at ₹8 each\nRoom 15", fixed.lines().take(2).joinToString("\n"))
        assertNotNull(Quantities.find(fixed, q.key)).also { assertEquals("12", it.value) }
    }

    @Test fun keepTwoFlagTwoUndoOnce() {
        val plan = Ripple.plan(a, "12", uses)
        val texts = mapOf("note" to Quantities.retext(note, q.key, "12")!!, "cards" to cards, "slides" to slides)
        val done = assertIs<Ripple.Applied>(Ripple.apply(texts, plan, setOf("task", "sum"), uses))
        assertTrue("- [ ] Print 12 copies" in done.texts.getValue("note") && "₹96" in done.texts.getValue("note"))
        assertEquals(cards, done.texts["cards"]); assertEquals(slides, done.texts["slides"])
        assertEquals(setOf("card", "slide"), done.uses.filter { it.review }.map { it.id }.toSet())
        // Unrelated writing after Keep survives Undo.
        val later = done.texts + ("note" to done.texts.getValue("note") + "\nCall the printer")
        val (back, missed) = Ripple.undo(later, plan.changes.filter { it.use.id in setOf("task", "sum") })
        assertTrue(missed.isEmpty()); assertTrue("₹120" in back.getValue("note") && "Call the printer" in back.getValue("note"))
    }

    @Test fun aChangedSlideIsAConflictAndNothingIsWritten() {
        val plan = Ripple.plan(a, "12", uses)
        val texts = mapOf("note" to note, "cards" to cards, "slides" to "# Printing\n- Print fifteen copies (my words)")
        val r = assertIs<Ripple.Conflict>(Ripple.apply(texts, plan, plan.changes.map { it.use.id }.toSet(), uses))
        assertEquals(listOf("slide"), r.stale.map { it.use.id })
    }

    @Test fun numbersAreTokensNotSubstrings() {
        assertEquals(null, Quantities.swap("Room 150, code 4K, ratio 1.5", "15", "12"))
        assertEquals("Print 12 copies, 15 pages", Quantities.swap("Print 15 copies, 15 pages", "15", "12"))
        assertEquals(listOf("2.5", "25"), Quantities.tokens("2.5 and 25").map { it.value })
        // Two lines of the same shape keep separate keys.
        val two = Quantities.of("Room 15\nRoom 16"); assertEquals(2, two.map { it.key }.toSet().size)
    }

    @Test fun aLoopIsCutAndEachUseChangesOnce() {
        val loop = listOf(Use("x", Anchor("n", "use:y", "15"), "n", "a 15", "a 15", How.COPY, "x"), Use("y", Anchor("n", "use:x", "15"), "n", "b 15", "b 15", How.COPY, "y"))
        val p = Ripple.plan(Anchor("n", "use:y", "15"), "12", loop)
        assertTrue(p.cycle); assertEquals(listOf("x", "y"), p.changes.map { it.use.id })
    }
}
