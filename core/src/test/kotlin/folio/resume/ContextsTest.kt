package folio.resume

import folio.Doc
import folio.Excerpt
import folio.Kind
import folio.Sample
import folio.Stroke
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContextsTest {
    private fun cp(d: Doc, page: Int = 0, pageId: String? = null, group: String? = null) = Checkpoint(d.id, null, page, null, null, 0, pageId, group)

    @Test fun aProofResumesAtTheFirstStepThatDoesNotFollowWithoutTheAnswer() {
        val d = Doc(kind = Kind.DRAFT, text = "Solve\n2x + 3 = 11\n2x = 14\nx = 7")
        val c = CatchUps.of(cp(d), null, d)
        val next = assertNotNull(c.next); assertTrue(next.text.startsWith("Resume at “2x = 14”"), next.text)
        assertFalse("x = 4" in next.text, "the answer stays hidden"); assertEquals("the first step that does not follow", c.signal)
        val unfinished = Doc(kind = Kind.DRAFT, text = "2x + 3 = 11\n2x = 8")
        val n2 = CatchUps.of(cp(unfinished), null, unfinished).next!!
        assertTrue(n2.text.startsWith("Resume after “2x = 8”. Hint:"), n2.text); assertFalse("x = 4" in n2.text)
    }

    @Test fun aPaperReopensAtItsQuestionAfterThePagesMove() {
        val ex = listOf(Excerpt(sourceId = "s", hash = "h", page = 2, label = "p3", rects = emptyList(), quote = "Effects faded after a week", comment = "Why only a week?"),
            Excerpt(sourceId = "s", hash = "h", page = 4, label = "p5", rects = emptyList(), quote = "Sample of 40 students"))
        val d = Doc(kind = Kind.PDF, pages = 5, pageIds = listOf("a", "b", "c", "d", "e"), excerpts = ex)
        val c = CatchUps.of(cp(d, page = 4, pageId = "e"), null, d)
        assertEquals(Lead.Place(2, null), c.next!!.lead); assertTrue("Why only a week?" in c.next!!.text)
        // Pages reordered: e and c move to the front; the excerpts move with their pages, and the place follows its page id.
        val moved = d.copy(pageIds = listOf("e", "c", "a", "b", "d"), excerpts = listOf(ex[0].copy(page = 1), ex[1].copy(page = 0)))
        val m = CatchUps.of(cp(d, page = 4, pageId = "e"), null, moved)
        assertEquals(Lead.Place(1, null), m.next!!.lead); assertEquals(Lead.Place(0, null), m.stopped!!.lead)
    }

    @Test fun meetingNotesShowOnlyTheOpenActionsWithTheirCorrection() {
        val d = Doc(kind = Kind.DRAFT, text = "Mira will send the draft Friday. [x] Room reserved. [ ] Attach the budget. Update — Mira will send it Monday instead.")
        val n = CatchUps.of(cp(d), null, d).next!!
        assertTrue(n.text.startsWith("2 open actions:"), n.text); assertTrue("Monday" in n.text && "Room reserved" !in n.text, n.text)
        assertIs<Lead.Actions>(n.lead)
    }

    @Test fun aDraftShowsItsSentenceBesideTheChangedSource() {
        val was = Doc(id = "src", title = "Study notes", kind = Kind.DRAFT, text = "Retrieval practice improved recall by 14 percentage points.")
        val now = was.copy(text = "Retrieval practice improved recall by 4 percentage points.")
        val d = Doc(kind = Kind.DRAFT, text = "Retrieval practice improved recall by 14 points, so we should\n\nUse it daily in every class, and then we can plan the next step and")
        val c = CatchUps.of(cp(d), null, d, listOf(was to now))
        val changed = assertNotNull(c.changed); assertTrue(changed.text.startsWith("“Study notes” changed under your sentence"), changed.text)
        assertEquals("Retrieval practice improved recall by 4 percentage points.", (changed.lead as Lead.Compare).after)
        assertTrue(c.stopped!!.text.startsWith("You stopped mid-paragraph"))
    }

    @Test fun aSketchIsReturnedToAndNotInterpreted() {
        val s = (1..5).map { Stroke(id = "s$it", page = 1, order = it.toLong(), group = "g", samples = listOf(Sample(1f, 1f), Sample(9f, 9f, 8))) }
        val d = Doc(kind = Kind.NOTE, pages = 2, strokes = s)
        val c = CatchUps.of(cp(d, page = 1, group = "g"), null, d)
        assertEquals(Lead.Zoom(1, "g"), c.next!!.lead); assertEquals("You were drawing on page 2: 5 strokes together.", c.stopped!!.text)
        assertNull(Contexts.sketch(cp(d, group = "gone"), d))
    }

    @Test fun theHotelStillWorks() {
        val before = Doc(id = "h", kind = Kind.DRAFT, text = "Seaview hotel: ₹4,000 per night for 3 nights")
        val c = CatchUps.of(Checkpoint("h", "r1"), before, before.copy(text = "Seaview hotel: ₹4,600 per night for 3 nights"))
        assertTrue("increases by ₹1,800" in c.changed!!.text, c.changed!!.text)
    }
}
