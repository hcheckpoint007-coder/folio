package folio.answer

import folio.Doc
import folio.Kind
import folio.Revision
import folio.research.keep
import folio.research.prediction
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BeforeTest {
    private val day = LocalDate.of(2026, 12, 10); private fun ms(d: LocalDate) = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    private val paper = Doc("p", "Paper", Kind.PDF, project = "M"); private val old = Doc("d", "My draft", Kind.DRAFT, project = "M", text = "# T\n\nRetrieval practice always lasts for months. It is cheap to do in class.\n\n> A quoted line that somebody else wrote down."); private val now = old.copy(text = "# T\n\nRetrieval practice lasted one day in the study. It is cheap to do in class.")
    private fun rev(d: Doc, on: LocalDate) = Revision("r$on", d, emptyList(), "me", ms(on))
    private fun said(a: Answer) = a.sections.joinToString("\n") { it.words }
    @Test fun whatWasMineIsToldApartFromWhatADraftSaid() {
        val early = prediction("I expect it to last.", "", "", emptyList(), listOf("folio://doc/p" to "Paper"), null, day.minusDays(2), "M", false); val late = prediction("I expect nothing.", "", "", emptyList(), listOf("folio://doc/p" to "Paper"), null, day.plusDays(2), "M", false); val kept = now.keep("x1", "always", day.minusDays(1).toString())
        val a = before(paper, listOf(paper, kept, early, late), ms(day), { if (it == "d") listOf(rev(old, day.minusDays(5)), rev(kept, day.plusDays(1))) else emptyList() }, "answer-0001", 1, ZoneOffset.UTC); val t = said(a); assertTrue("I expect it to last." in t && "I expect nothing" !in t, t); assertTrue("you kept “always”" in t, t)
        val parts = a.sections.map { it.now.blocks[0].text }; val then = parts.indexOf("What your drafts said then and do not say now"); val still = parts.indexOf("What your drafts said then and still say"); assertTrue(then in 1 until still); assertTrue("always lasts for months" in parts[then + 1]); assertTrue("cheap to do in class" in parts[still + 1]); assertTrue("somebody else" !in t, "A quotation is no belief"); assertTrue("not always what you believed" in t); assertTrue(a.grounds.containsAll(listOf("p", "d", early.id)))
        val none = before(paper, listOf(paper, now), ms(day), { listOf(rev(now, day.plusDays(1))) }, "answer-0002", 1, ZoneOffset.UTC); assertTrue("Nothing of your own stood in M" in said(none)); assertTrue("private" !in said(before(paper, listOf(paper, old.copy(text = "A private sentence of some length.", localOnly = true)), ms(day), { listOf(rev(old, day.minusDays(1))) }, "answer-0003", 1, ZoneOffset.UTC)))
    }
    @Test fun aColumnHoldsTheirWordsOrNotStated() {
        val one = Doc("a", "Sleep", Kind.PDF, pageText = listOf("After a day recall was 72%.", "The students were paid ten euros each for taking part.")); val two = Doc("b", "Rest", Kind.PDF, pageText = listOf("After a week recall was 51%.")); val table = Block(Part.TABLE, rows = listOf(listOf("Passage", "Reported"), listOf("Sleep [E1]", "72%"), listOf("Rest [E2]", "51%"), listOf("Unknown", "1%")))
        val a = Answer("answer-0001", "Q", doc = "n", sources = listOf(Source("E1", "After a day recall was 72%.", "Sleep, p. 1", "a", "ha"), Source("E2", "After a week recall was 51%.", "Rest, p. 1", "b", "hb")), sections = listOf(Section("s1", listOf(Version(listOf(table), By.FOLIO, at = 1)))), route = "On this device")
        val b = a.column("s1", "payment of students", listOf(one, two), 2); val r = b["s1"]!!.now.blocks[0].rows; assertEquals(listOf("Passage", "Reported", "payment of students"), r[0]); assertEquals("Not stated", r[1][2]); val c = a.column("s1", "students paid", listOf(one, two), 2); val q = c["s1"]!!.now.blocks[0].rows; assertEquals("The students were paid ten euros each for taking part. [E3]", q[1][2]); assertEquals("Not stated", q[2][2]); assertEquals("Not stated", q[3][2]); assertEquals(Source("E3", "The students were paid ten euros each for taking part.", "Sleep, p. 2", "a", "ha", page = 1), c.sources[2].copy(place = "Sleep, p. 2")); assertEquals(2, c["s1"]!!.versions.size); assertEquals(table, c.choose("s1", 0)["s1"]!!.now.blocks[0])
        assertEquals("After a day recall was 72%. [E1]", a.column("s1", "recall", listOf(one, two), 2)["s1"]!!.now.blocks[0].rows[1][2]); assertEquals(a, a.column("s1", "  ", listOf(one), 2)); assertEquals(a, a.column("s9", "x", listOf(one), 2)); assertTrue(Check.of(c, c["s1"]!!).none { it.kind == Remark.Kind.TROUBLE }, Check.of(c, c["s1"]!!).toString())
    }
    /** A column of Folio's own beside what AI wrote does not make the rest of the table Folio's. */
    @Test fun aTableAIWroteKeepsItsMarkWithAColumnMore() {
        val one = Doc("a", "Sleep", Kind.PDF, pageText = listOf("After a day recall was 72%.")); val table = Block(Part.TABLE, rows = listOf(listOf("Passage", "Reported"), listOf("Sleep [E1]", "72%")))
        fun made(by: By, route: String) = Answer("answer-0002", "Q", doc = "n", sources = listOf(Source("E1", "After a day recall was 72%.", "Sleep, p. 1", "a", "ha")), sections = listOf(Section("s1", listOf(Version(listOf(table), by, at = 1, route = route)))), route = route).column("s1", "recall", listOf(one), 2)
        val ai = made(By.MODEL, "Claude · some-model"); assertEquals(By.MODEL, ai["s1"]!!.now.by); assertEquals("Claude · some-model", ai["s1"]!!.now.route); assertEquals(3, ai["s1"]!!.now.blocks[0].rows[0].size); assertTrue("*AI · " in ai.markdown(listOf("s1")), ai.markdown(listOf("s1")))
        val own = made(By.FOLIO, "On this device"); assertEquals(By.FOLIO, own["s1"]!!.now.by); assertTrue("*AI" !in own.markdown(listOf("s1")))
    }
}
