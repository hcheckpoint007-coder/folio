package folio.correct

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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

/** Defects found by going through the first version again, each reproduced here. */
class CorrectAgainTest {
    private val line = "Print 15 copies at ₹8 each"; private val total = Totals.find(line)!!
    private val qs = Quantities.of(line); private val copies = Anchor("n", qs[0].key, "15"); private val price = Anchor("n", qs[1].key, "8")
    private val text = "$line\nRoom 15\n${total.line}"
    private val uses = listOf(
        Use("sum", copies, "n", total.line, total.field, How.PRODUCT, "Total", factor = "8", currency = "₹"),
        Use("cost", price, "n", total.line, total.field, How.PRODUCT, "Total", factor = "15", currency = "₹", price = true),
        Use("card", copies, "c", "A: 15", "A: 15", How.REVIEW, "Practice card"))
    private fun correct(texts: Map<String, String>, a: Anchor, to: String, uses: List<Use>, keep: Set<String>): Ripple.Applied {
        val t = texts + (a.doc to Quantities.retext(texts.getValue(a.doc), a.key, to)!!)
        return assertIs<Ripple.Applied>(Ripple.apply(t, Ripple.plan(a, to, uses), keep, uses)) }

    @Test fun aCorrectedPriceRecalculatesTheTotalBeforeAndAfterTheQuantity() {
        val one = correct(mapOf("n" to text, "c" to "A: 15"), copies, "12", uses, setOf("sum"))
        assertTrue("12 × ₹8 = ₹96" in one.texts.getValue("n"))
        val two = correct(one.texts, price, "9", one.uses, setOf("cost"))
        assertTrue("12 × ₹9 = ₹108" in two.texts.getValue("n"), two.texts.toString())
        val three = correct(two.texts, copies.copy(value = "12"), "10", two.uses, setOf("sum"))
        assertTrue("10 × ₹9 = ₹90" in three.texts.getValue("n"), three.texts.toString())
    }
    @Test fun aCardLeftForReviewIsStillOfferedAfterASecondCorrection() {
        val one = correct(mapOf("n" to text, "c" to "A: 15"), copies, "12", uses, setOf("sum"))
        val card = Ripple.plan(copies.copy(value = "12"), "10", one.uses).changes.single { it.use.id == "card" }
        assertEquals("A: 10", card.newField); assertTrue("Written from 15" in card.reason)
        // Back to 15: the card was right all along, so nothing is asked and nothing stays flagged.
        val back = correct(one.texts, copies.copy(value = "12"), "15", one.uses, setOf("sum"))
        assertFalse(back.uses.single { it.id == "card" }.review)
    }
    @Test fun twoEqualNumbersOnOneLineAreNeverConfused() {
        val u = Use("u", Anchor("n", "k", "15"), "n", "15 copies, 15 pages", "15 copies, 15 pages", How.COPY, "Row", at = 1)
        assertEquals("15 copies, 12 pages", Ripple.plan(u.from, "12", listOf(u)).changes.single().newField)
    }
    @Test fun aLookalikeLineIsLeftAlone() {
        val u = Use("u", copies, "n", "Bring 15", "Bring 15", How.COPY, "Row"); val t = mapOf("n" to "Bring 15\nmine above, Folio's below\nBring 15")
        val r = assertIs<Ripple.Applied>(Ripple.apply(t, Ripple.plan(copies, "12", listOf(u)), setOf("u"), listOf(u)))
        assertEquals("Bring 15\nmine above, Folio's below\nBring 12", r.texts["n"])
    }
    @Test fun linksFollowAMovedLineAnOrdinaryUndoAndAHandMadeChange() {
        val added = "Print 3 copies at ₹2 each\n$text"
        val moved = Ripple.settle(uses, null, { if (it == "n") added else "A: 15" }, { if (it == "n") added else "A: 15" })
        assertEquals("15", Quantities.find(added, moved.single { it.id == "sum" }.from.key)!!.value)
        val one = correct(mapOf("n" to text, "c" to "A: 15"), copies, "12", uses, setOf("sum"))
        val kept = Kept(copies, "12", Ripple.plan(copies, "12", uses).changes.filter { it.use.id == "sum" }, uses)
        val undone = Ripple.settle(one.uses, kept, { if (it == "n") text else "A: 15" }, { if (it == "n") text else "A: 15" })
        assertEquals(uses, undone, "the editor's own Undo gives the links back")
        val byHand = text.replaceFirst("15", "20")
        assertTrue(Ripple.settle(uses, null, { if (it == "n") byHand else "A: 15" }, { if (it == "n") byHand else "A: 15" }).filter { it.from.key == copies.key }.all { it.review })
    }
    @Test fun anUnreadableBookIsSetAsideAndUndoOutlivesTheApp() {
        val dir = java.nio.file.Files.createTempDirectory("links").toFile(); val f = java.io.File(dir, "uses.json"); f.writeText("{half a bo")
        val book = UseBook(f); assertTrue(book.all().isEmpty()); book.add(uses)
        assertTrue(dir.listFiles()!!.any { it.name.contains("unreadable") && it.readText() == "{half a bo" }); assertEquals(3, UseBook(f).all().size)
        val k = Kept(copies, "12", Ripple.plan(copies, "12", uses).changes, uses); book.keep(k); assertEquals(k, UseBook(f).kept()); dir.deleteRecursively()
    }
}

/** Numbers that read two ways, and numbers that are only part of a longer one. */
class NumberReadingTest {
    @Test fun aCorrectionIsReadByTheRuleOfThePlaceItGoesTo() {
        val (copies, price) = Quantities.of("15 copies at €8 each")
        assertTrue(Quantities.twoWays(copies, "12,50")); assertTrue(Quantities.twoWays(price, "12,50"))
        assertTrue(Quantities.twoWays(price, "1.200")); assertEquals(false, Quantities.twoWays(copies, "1.200"))
        for (v in listOf("12", "12.50", "1,250")) { assertEquals(false, Quantities.twoWays(copies, v), v); assertEquals(false, Quantities.twoWays(price, v), v) }
    }

    @Test fun aPriceThatReadsTwoWaysGivesNoTotal() {
        for (l in listOf("15 copies at €12,50 each", "15 copies at €1,5 each", "15 copies at €1.200 each")) {
            assertEquals(null, Totals.find(l), l)
            assertTrue("can be read two ways" in assertFailsWith<Said> { Links.total(folio.Doc(id = "n", text = l)) }.message!!, l)
        }
        assertTrue("No line here says" in assertFailsWith<Said> { Links.total(folio.Doc(id = "n", text = "Room 15")) }.message!!)
        // Written so that there is one reading, each is exact.
        assertEquals("15 × €12.50 = €187.5", Totals.find("15 copies at €12.50 each")!!.field)
        assertEquals("2.5 × ₹1,250 = ₹3,125", Totals.find("2.5 kg at ₹1,250 per kg")!!.field)
        assertEquals("4 × $1,250.75 = $5,003", Totals.find("4 desks at $1,250.75 each")!!.field)
        assertEquals("1,500 × ₹8 = ₹12,000", Totals.find("1,500 copies at ₹8 each")!!.field)
    }

    @Test fun aCorrectionThatReadsTwoWaysRecalculatesNothing() {
        val l = "15 copies at €12.50 each"; val t = Totals.find(l)!!; val price = Quantities.of(l).last()
        val u = Use("cost", Anchor("n", price.key, "12.50"), "n", t.line, t.field, How.PRODUCT, "Total", factor = "15", currency = "€", price = true)
        val p = Ripple.plan(u.from, "13,50", listOf(u)); assertTrue(p.changes.isEmpty()); assertEquals(listOf(u), p.unreachable)
        assertEquals("15 × €13.50 = €202.5", Ripple.plan(u.from, "13.50", listOf(u)).changes.single().newField)
        assertFalse(Quantities.same("12,50", "1250")); assertTrue(Quantities.same("1,250", "1250") && Quantities.same("12,50,000", "1250000"))
    }

    @Test fun onlyAWholeNumberIsOfferedForCorrection() {
        for (t in listOf("Buy 12.5kg rice", "Order 1,500kg sand", "Buy 12,5 kg rice", "Pay €12,50", "Pay €1.200", "Meet at 10.30am")) assertEquals(emptyList(), Quantities.of(t).map { it.value }, t)
        assertEquals(listOf("12.5", "1,500", "3.142", "12,50,000"), Quantities.of("12.5 kg and 1,500 bags, 3.142 and ₹12,50,000.").map { it.value })
        assertEquals(null, Quantities.swap("Buy 12.5kg rice", "12", "15")); assertEquals("Buy 12.5kg rice, 15 bags", Quantities.swap("Buy 12.5kg rice, 12 bags", "12", "15"))
    }

    /** The keys here were worked out by the first version and stand in people's notes: they are found as before, and a partial number is never rewritten. */
    @Test fun aLinkStoredByTheFirstVersionIsFoundAndChangesNoWrongNumber() {
        val text = "Buy 12.5kg rice and 3 pans"; val part = "-pubff5.0#0"; val pans = "-pubff5.0#1"
        assertEquals("12", Quantities.find(text, part)!!.value); assertEquals("3", Quantities.find(text, pans)!!.value)
        assertEquals(listOf(pans), Quantities.of(text).map { it.key }, "the number after it keeps its place")
        val stored = kotlinx.serialization.json.Json.decodeFromString(Use.serializer(), """{"id":"u","from":{"doc":"n","key":"$part","value":"12"},"doc":"n","line":"- [ ] $text","field":"- [ ] $text","how":"COPY","label":"Checklist row","at":0}""")
        assertEquals(listOf(stored), Ripple.settle(listOf(stored), null, { text }, { text }), "nothing changed, so nothing is flagged")
        assertEquals(null, Quantities.retext(text, part, "15"))
        val p = Ripple.plan(stored.from, "15", listOf(stored)); assertTrue(p.changes.isEmpty()); assertEquals(listOf(stored), p.unreachable)
        assertEquals("Buy 12.5kg rice and 4 pans", Quantities.retext(text, pans, "4"))
        val whole = stored.copy(from = Anchor("n", pans, "3"), at = 1)
        assertEquals("- [ ] Buy 12.5kg rice and 4 pans", Ripple.plan(whole.from, "4", listOf(whole)).changes.single().newField)
    }
}
