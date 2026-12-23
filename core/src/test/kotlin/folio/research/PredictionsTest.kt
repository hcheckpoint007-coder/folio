package folio.research

import folio.Doc
import folio.Excerpt
import folio.Hit
import folio.Kind
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PredictionsTest {
    private val day = LocalDate.of(2026, 12, 20); private val marker = "zebra-marker-7141"
    private val paper = Doc("paper-a", "Paper A", Kind.PDF, project = "Memory", pdfHash = "x", pageText = listOf("Retrieval practice helped after one day in this group.", "After seven days the $marker gap between retrieval practice and rereading was 51% against 50%. The rest of this page is about the method of the study."),
        excerpts = listOf(Excerpt("held-one", "paper-a", "x", 1, "2", emptyList(), "After seven days the $marker gap between retrieval practice and rereading was 51% against 50%.").with(Finding(Reading("retrieval", "51".toBigDecimal(), "%"), Reading("rereading", "50".toBigDecimal(), "%")), "Note $marker"), Excerpt("free-one", "paper-a", "x", 0, "1", emptyList(), "Retrieval practice helped after one day")))
    private val other = Doc("paper-b", "Paper B $marker", Kind.PDF, project = "Memory", pageText = listOf("Another paper on retrieval practice after seven days, $marker."))
    private val words = "I expect the seven-day gap to be at least 5 percentage points."
    private fun made(held: String = "folio://excerpt/held-one", had: LocalDate? = null) = prediction(words, "students, seven days", "a gap under 2 points", listOf("folio://excerpt/free-one" to "Paper A, p. 1"), listOf(held to "Paper A, p. 2"), had, day, "Memory", false)

    @Test fun whatWasExpectedStaysWordForWord() {
        val d = made(); val p = d.prediction()!!; assertEquals(words, p.words); assertEquals("students, seven days", p.about); assertEquals("a gap under 2 points", p.mind); assertEquals(day, p.written); assertEquals(listOf("folio://excerpt/held-one"), p.held); assertNull(p.opened); assertNull(p.had); assertTrue("before opening the result" in d.text)
        val open = d.opening(day.plusDays(1), "51% against 50%"); assertEquals(day.plusDays(1), open.prediction()!!.opened); assertTrue(open.text.startsWith(d.text.trimEnd())); assertEquals(open, open.opening(day.plusDays(9), "again")); assertNull(open.prediction()!!.changed, "Opening it says nothing about a changed mind")
        val end = open.concluding(true, "the gap is gone").correcting(day.plusDays(2), "I meant adults"); val q = end.prediction()!!; assertEquals(true, q.changed); assertEquals("the gap is gone", q.why); assertEquals(listOf(day.plusDays(2) to "I meant adults"), q.corrections); assertEquals(words, q.words); assertEquals(false, end.concluding(false, "").prediction()!!.changed)
        assertFailsWith<IllegalArgumentException> { d.concluding(true, "") }; assertFailsWith<IllegalArgumentException> { d.correcting(day, " ") }; assertFailsWith<IllegalArgumentException> { prediction(" ", "", "", emptyList(), listOf("a" to "b"), null, day, "P", false) }; assertNull(Doc(text = d.text).prediction())
        val late = made(had = day.minusDays(2)); assertTrue("so I may have read it before" in late.text && "before opening" !in late.text); assertEquals(day.minusDays(2), late.prediction()!!.had)
        val f = paper.excerpts[0].finding(); assertEquals(false, p.holds(f)); assertNull(p.holds(null)); assertEquals(true, p.copy(words = "The gap is at most 3 points").holds(f)); assertNull(p.copy(words = "It will help").holds(f))
    }
    /** One invented word stands only in what is held back. It may turn up nowhere until the result is opened. */
    @Test fun whatIsHeldBackIsFoundNowhere() {
        for (held in listOf("folio://excerpt/held-one", "folio://doc/paper-a")) { val d = made(held); val docs = listOf(paper, d); val open = docs.withoutHeld(); assertFalse(marker in open.toString()); assertEquals(held.startsWith("folio://excerpt"), open.any { it.id == "paper-a" })
            val found = inquire("gap seven days retrieval rereading", docs, true); assertFalse(marker in found.found.toString(), held); assertFalse(marker in folio.answer.Local.answer(found, d, "", { "" }).toString()); assertFalse(marker in Evidence(docs, forPrivate = true).let { e -> e.all.toString() }); assertFalse(marker in contrasts(found.found).toString())
            val h = Held(docs); assertFalse(h.shows(Hit(paper, "…$marker…", 1))); assertEquals(held.startsWith("folio://excerpt"), h.shows(Hit(paper, "helped after one day", 0)))
            val after = listOf(paper, d.opening(day, "")); assertTrue(after.withoutHeld() == after); assertTrue(marker in inquire("gap seven days retrieval rereading", after, true).found.toString()) }
        if (true) { val open = listOf(paper, made()).withoutHeld().first { it.id == "paper-a" }; assertTrue("method of the study" in open.pageText[1]); assertEquals(listOf("free-one"), open.excerpts.map { it.id }) }
        // Words that cannot be found on the page close the whole page, and nothing else.
        val odd = paper.copy(pageText = listOf(paper.pageText[0], "The page reads $marker differently here.")); assertEquals(listOf(odd.pageText[0], ""), listOf(odd, made()).withoutHeld()[0].pageText); assertFalse(Held(listOf(made("folio://doc/paper-b"))).cover(other) != null)
    }
    @Test fun aPictureOfAHeldPageIsCovered() { val one = Held(listOf(made())); assertTrue(one.covers(paper, 1) && !one.covers(paper, 0) && !one.covers(other, 0)); assertTrue(Held(listOf(made("folio://doc/paper-a"))).covers(paper, 0)); assertFalse(Held(listOf(made().opening(day, ""))).covers(paper, 1)) }
    /** At least 5 points were expected and 1 was found: 4 below. Changing the note afterwards leaves what was written first in its earlier version. */
    @Test fun theResultSaysHowFarItLiesFromWhatWasExpected() {
        val d = made(); val open = d.opening(day, ""); assertEquals("Not as expected: it is 1 percentage point, 4 points below the 5 you named.", open.compared(listOf(paper, open))!!.verdict); val met = open.copy(text = open.text.replace("at least 5", "at least 1")); assertEquals("As expected: it is 1 percentage point.", met.compared(listOf(paper, met))!!.verdict); assertEquals("", d.compared(listOf(paper, d))!!.verdict, "Nothing is said before it is open")
        val root = kotlin.io.path.createTempDirectory("predict").toFile(); val store = folio.Store(root); store.save(d); val first = store.history(d.id).size; store.save(met, store.get(d.id)!!); assertTrue(store.history(d.id).size > first); assertTrue(store.history(d.id).any { it.doc.prediction()?.words == words }); store.close(); root.deleteRecursively()
    }

    @Test fun whatIsHeldBackIsCoveredWhereverItStands() {
        val said = "gap was 51% against 50%"; val twice = paper.copy(pageText = listOf("Nothing.", "First the $said. Later again: the gap was\n51% against 50%, as shown."), excerpts = listOf(Excerpt("held-one", "paper-a", "x", 1, "2", emptyList(), said)))
        val open = listOf(twice, made("folio://excerpt/held-one")).withoutHeld().first { it.id == "paper-a" }; assertFalse("51%" in open.pageText[1], open.pageText[1]); assertTrue("as shown" in open.pageText[1])
    }
}
