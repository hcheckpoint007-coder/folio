package folio.research

import folio.*
import kotlin.math.hypot
import kotlin.test.*

class RelationsTest {
    private val paper = Doc(id = "p", title = "Paper", kind = Kind.PDF, excerpts = listOf(Excerpt(id = "e1", sourceId = "p", hash = "h", page = 0, label = "1", rects = emptyList(), quote = "a passage")))
    private val note = Doc(id = "n", title = "Note", text = "See [a passage](folio://excerpt/e1) and [again](folio://excerpt/e1)\n\n- [The other](folio://doc/o)")
    private val other = Doc(id = "o", title = "Other", text = "Back to [Note](folio://doc/n)")
    private val lone = Doc(id = "l", title = "Alone", text = "No links, and one to nowhere: folio://doc/gone")

    @Test fun everyTieIsWrittenDownSomewhere() {
        val r = relations(note, listOf(paper, note, other, lone)); assertEquals(listOf("n", "p", "o"), r.docs.map { it.id }); assertEquals(0, r.more)
        assertEquals(setOf(Tie("n", "p", Why.CITES, 2, "See a passage and again"), Tie("n", "o", Why.LINK, 1, "The other"), Tie("o", "n", Why.LINK, 1, "Back to Note")), r.ties.toSet()); assertEquals(listOf("n"), r.near("p"))
        val alone = relations(lone, listOf(paper, note, other, lone)); assertEquals(listOf("l"), alone.docs.map { it.id }); assertTrue(alone.ties.isEmpty())
    }
    @Test fun trashHasNoPartInItAndWhatIsOpenCountsAsItIsNow() {
        val r = relations(note.copy(text = "[Other](folio://doc/o)"), listOf(paper, note, other.copy(deleted = true))); assertEquals(listOf("n"), r.docs.map { it.id }); assertTrue(r.ties.isEmpty())
    }
    @Test fun handwritingIsTiedByItsLinkAndByItsMark() {
        val ink = Doc(id = "i", title = "Ink", strokes = listOf(Stroke(id = "s1", samples = listOf(Sample(0f, 0f)), link = "folio://excerpt/e1"))); val about = Doc(id = "a", title = "About", text = "[that line](folio://stroke/s1)")
        val r = relations(ink, listOf(ink, paper, about)); assertEquals(setOf(Why.INK, Why.LINK), r.ties.map { it.why }.toSet()); assertEquals(setOf("p", "a"), r.near("i").toSet())
    }
    @Test fun aBoardHasCards() {
        val board = newSpace("Board", "Inbox", false).copy(id = "b").let { d -> d.with(d.space()!!.let { s -> Space(s.title, listOf(Space.Card("c1", 0, 0, "folio://doc/n", "Note")), emptyList()) }) }
        assertEquals(listOf(Why.CARD), relations(note, listOf(board, note)).ties.map { it.why })
    }
    @Test fun withManyTheClosestAreShownAndTheRestIsCounted() {
        val many = (1..40).map { n -> Doc(id = "d$n", title = "D$n", text = "[Note](folio://doc/n) ".repeat(if (n == 33) 5 else 1)) }; val r = relations(note.copy(text = ""), many + note, 12); assertEquals(13, r.docs.size); assertEquals("d33", r.docs[1].id); assertEquals(28, r.more)
    }
    @Test fun nothingStandsOnAnythingElse() {
        for (n in listOf(1, 5, 6, 7, 18)) { val many = (1..n).map { Doc(id = "d$it", title = "D$it", text = "[Note](folio://doc/n)") }; val r = relations(note.copy(text = ""), many + note, 18); val at = r.arranged(); assertEquals(r.docs.size, at.size); assertEquals(at, r.arranged())
            val p = at.values.toList(); for (i in p.indices) for (j in i + 1 until p.size) { val dx = kotlin.math.abs(p[i].first - p[j].first); val dy = kotlin.math.abs(p[i].second - p[j].second); assertTrue(dx >= 190 || dy >= 76, "$n: $i and $j stand ${hypot(dx, dy)} apart") } }
    }
}
