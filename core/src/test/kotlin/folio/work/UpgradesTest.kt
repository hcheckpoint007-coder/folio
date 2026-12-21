package folio.work

import folio.find.Connect
import folio.find.Note
import folio.study.ExamPlan
import folio.study.Transfer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The outcome each of the seven earlier screens must reach, beyond keeping what it was given. */
class UpgradesTest {
    @Test fun examPlanReschedulesMissedTopicsWhenTimeShrinks() {
        val ch = listOf("Limits", "Derivatives", "Integrals", "Series")
        val (plan, dropped) = ExamPlan.reschedule(ch, done = setOf("Limits", "Derivatives"), missed = setOf("Derivatives"), minutesLeft = 40)
        assertEquals(40, ExamPlan.total(plan)); assertEquals("Derivatives", plan.first().what)
        assertEquals(listOf("Series"), dropped, "what no longer fits is named")
    }

    @Test fun connectionsRejectASameNameDecoyAndCanFindNothing() {
        val here = Note("a", "Mira", "Mira will send the draft budget on Monday.")
        val decoy = Note("b", "Mira", "Mira likes green tea in the morning.")
        val real = Note("c", "Budget", "The draft budget needs the room costs before Monday.")
        assertEquals(listOf("c"), Connect.rank(here, listOf(decoy, real)).map { it.note.id })
        assertTrue(Connect.rank(here, listOf(decoy)).isEmpty())
    }

    @Test fun teachingTransfersAndChangesItsHint() {
        assertEquals("At that rate, how many visits in 4 minutes?" to "12", Transfer.of("The feeder receives three visits per minute."))
        assertNull(Transfer.of("Birds prefer sunflower seeds."))
        assertNotEquals(Transfer.hint("three", 1), Transfer.hint("three", 2)); assertTrue("three" !in Transfer.hint("three", 2))
    }

    @Test fun organizingKeepsOrderAndEveryBacklink() {
        val idx = Shapes.organize(listOf("# A\nsee folio://doc/x1", "b first", "b second folio://doc/y2#p3", "# B\nend"))
        assertEquals(listOf(0, 1, 2), idx[0].pages.map { it.page })
        assertEquals(listOf("folio://doc/x1"), idx[0].pages[0].links); assertEquals(listOf("folio://doc/y2#p3"), idx[0].pages[2].links)
    }

    @Test fun formattingMakesHierarchyVisibleAndKeepsFiguresAndOrder() {
        val messy = "Feeder study\n\nThe feeder receives visits.\n\nMethod\n\nCount for one hour.\n![chart](folio://img/1)\n"
        val clean = Shapes.professional(messy)
        assertTrue(clean.startsWith("# Feeder study\n"), clean); assertTrue("## Method" in clean, clean); assertTrue("![chart](folio://img/1)" in clean)
        assertTrue(Shapes.keepsEveryWord(messy, clean))
    }

    @Test fun slidesHaveSourcesOverflowReorderAndReopen() {
        val long = "x".repeat(10) + " " + (1..40).joinToString(" ") { "word$it" }
        val deck = Shapes.deck("# Feeder\n- Three visits\n- $long", source = "Feeder study, page 1")
        assertTrue(deck[0].points[1].endsWith(" …") && deck[0].points[1].length <= Shapes.LONGEST + 2); assertTrue("word40" in deck[0].notes)
        val two = deck + Shapes.Slide("Method", listOf("Count"), source = "page 2")
        val swapped = Shapes.moved(two, 1, up = true)!!; assertEquals(listOf("Method", "Feeder"), swapped.map { it.title })
        assertNull(Shapes.moved(two, 0, up = true))
        val back = Shapes.readDeck(Shapes.writeDeck(swapped))
        assertEquals(swapped.map { Triple(it.title, it.points, it.source) }, back.map { Triple(it.title, it.points, it.source) })
        assertTrue("word40" in back[1].notes)
    }
}
