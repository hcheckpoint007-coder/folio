package folio.research

import folio.Doc
import folio.Excerpt
import folio.Kind
import folio.Stroke
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpaceTest {
    private fun f(a: String, b: String) = Finding(Reading("retrieval", a.toBigDecimal(), "%"), Reading("rereading", b.toBigDecimal(), "%"))
    private val a = Doc("pa", "Paper A", Kind.PDF, excerpts = listOf(Excerpt("xa", "pa", "h", 1, "2", emptyList(), "72% against 58% after a day").with(f("72", "58"), ""))); private val b = Doc("pb", "Paper B", Kind.PDF, excerpts = listOf(Excerpt("xb", "pb", "h", 0, "1", emptyList(), "51% against 50% after a week").with(f("51", "50"), "")))
    private val draft = Doc("d", "My draft", Kind.DRAFT, text = "It helps [A](folio://excerpt/xa)."); private val ink = Doc("n", "Note", strokes = listOf(Stroke(id = "s1", page = 2, group = "g", transcript = "why a week?"), Stroke(id = "s2", page = 2, group = "g"))); private val docs = listOf(a, b, draft, ink)
    private fun board(): Pair<Doc, Space> { var s = newSpace("Memory", "P", false).space()!!; for ((l, w) in listOf("folio://excerpt/xa" to "Paper A, p. 2", "folio://excerpt/xb" to "Paper B, p. 1", "folio://doc/d" to "My draft", "folio://stroke/s1" to "why a week?", null to "It fades: within a [week]")) s = s.add(l, w, 100, 100).first; s = s.connect("c1", "c5", "a day is not a week"); return newSpace("Memory", "P", false).with(s) to s }

    @Test fun aBoardIsItsOwnList() {
        val (d, s) = board(); assertEquals(s, d.space()); assertEquals(5, s.cards.size); assertTrue("- c5 at " in d.text && ": It fades: within a [week]" in d.text && "- c1 → c5: a day is not a week" in d.text, d.text); assertEquals(0, d.unread()); assertNull(draft.space())
        // No card covers another, and the same thing is put there once.
        for ((i, x) in s.cards.withIndex()) for (y in s.cards.drop(i + 1)) assertTrue(Math.abs(x.x - y.x) >= Space.WIDE || Math.abs(x.y - y.y) >= Space.HIGH, "$x $y"); assertEquals(s to "c2", s.add("folio://excerpt/xb", "again", 0, 0)); assertEquals("c6", s.add(null, "Another", 0, 0).second)
        val moved = s.move("c2", -900, 12); assertEquals(-900, d.with(moved).space()!!["c2"]!!.x); assertEquals(s.lines, moved.lines); assertEquals("Now this", s.reword("c5", "Now\n this")["c5"]!!.words); assertEquals(s, s.reword("c1", "not a finding")); assertEquals(emptyList(), s.remove("c5").lines); assertEquals(4, s.remove("c5").cards.size)
        assertFailsWith<IllegalArgumentException> { s.connect("c1", "c1", "x") }; assertFailsWith<IllegalArgumentException> { s.connect("c1", "c2", " ") }; assertFailsWith<IllegalArgumentException> { s.connect("c1", "c99", "x") }; assertEquals(1, s.connect("c5", "c1", "another reason").lines.size); assertEquals(0, s.disconnect("c5", "c1").lines.size)
    }
    @Test fun whatThePersonTypedInTheListStays() {
        val (d, s) = board(); val typed = d.copy(text = d.text + "\nMy own remark.\n- c9 at nowhere: broken\n- c1 → c77: to nothing\n"); assertEquals(s, typed.space()); assertEquals(1, typed.unread()); val again = typed.with(s.move("c1", 5, 5)); assertTrue("My own remark." in again.text && "c9 at nowhere" in again.text); assertEquals(again.text, again.with(again.space()!!).text); assertEquals(5, again.space()!!["c1"]!!.x)
    }
    /** A line copied to make another card, a second reason, and a connection to a card that was taken out by hand: none of it goes when a card is moved. */
    @Test fun whatWasWrittenByHandInAListIsNotLostWhenACardMoves() {
        val (d, s) = board(); val typed = d.copy(text = d.text + "- c5 at 40, 40: My second finding\n- c5 → c1: it was tired students\n- c1 → c77: a card that is gone\n"); val read = typed.space()!!
        assertEquals(6, read.cards.size); val mine = read.cards.last(); assertEquals("My second finding", mine.words); assertTrue(mine.id !in s.cards.map { it.id } && mine.id != "c77", mine.id); assertEquals("It fades: within a [week]", read["c5"]!!.words)
        assertEquals(listOf("a day is not a week; it was tired students"), read.lines.map { it.why })
        val again = typed.with(read.move("c2", 5, 5)); assertEquals(6, again.space()!!.cards.size); assertTrue("My second finding" in again.text && "it was tired students" in again.text && "a card that is gone" in again.text, again.text); assertEquals(again.text, again.with(again.space()!!).text); assertEquals(1, again.unread())
        // A number that an old line still names is not given to a new card, which that line would then be tied to.
        var more = again; repeat(90) { more = more.with(more.space()!!.add(null, "Card $it", 0, 0).first) }; assertNull(more.space()!!["c77"]); assertEquals(96, more.space()!!.cards.size); assertEquals(1, more.space()!!.lines.size); assertTrue("a card that is gone" in more.text)
        // What is taken off the board goes with its own lines and no others.
        val less = again.with(again.space()!!.remove("c5")); assertTrue("It fades" !in less.text && "tired" !in less.text && "My second finding" in less.text, less.text); assertEquals(5, less.space()!!.cards.size)
    }
    @Test fun cardsShowTheirSourceAsItIsNow() {
        val (_, s) = board(); val x = s.faces(docs, true).associateBy { it.card.id }; assertEquals("72% against 58% after a day", x["c1"]!!.words); assertEquals(1, x["c1"]!!.page); assertEquals("It helps A.", x["c3"]!!.words); assertEquals("why a week?", x["c4"]!!.words); assertEquals(Space.State.OWN, x["c5"]!!.state)
        assertEquals(Space.State.GONE, s.faces(docs - a, true)[0].state); assertEquals(Space.State.GONE, s.faces(docs - a + a.copy(deleted = true), true)[0].state); val shut = s.faces(docs - a + a.copy(localOnly = true), false)[0]; assertEquals(Space.State.CLOSED, shut.state); assertTrue("72%" !in shut.words && "Paper A" !in shut.title)
        val later = docs + prediction("I expect it to fade.", "", "", emptyList(), listOf("folio://excerpt/xb" to "Paper B, p. 1"), null, LocalDate.of(2026, 12, 20), "P", false); assertTrue("51%" !in s.faces(later, true)[1].words); assertTrue(s.hints(later, true).none { "51" in it.why || "1 percentage" in it.why })
    }
    @Test fun suggestionsNameTheirReasonAndChangeNothing() {
        val (_, s) = board(); val h = s.hints(docs, true); assertEquals(setOf("c3" to "c1", "c1" to "c2"), h.map { it.from to it.to }.toSet()); assertTrue("cites this passage" in h.map { it.why } && h.any { "14 percentage points" in it.why && "1 percentage point" in it.why }, h.toString()); assertEquals(1, s.lines.size); assertTrue(s.connect("c3", "c1", "cites").hints(docs, true).none { setOf(it.from, it.to) == setOf("c1", "c3") })
        var big = Space("Big", emptyList(), emptyList()); repeat(400) { big = big.add(null, "Card $it", 0, 0).first }; assertEquals(400, big.heaps(100_000).sumOf { it.size }); assertTrue(big.heaps(4000).size < 60); assertFailsWith<IllegalArgumentException> { big.add(null, "one more", 0, 0) }; val d = newSpace("Big", "P", false).with(big); val t = System.nanoTime(); d.space(); assertTrue(System.nanoTime() - t < 400_000_000)
    }
    @Test fun aFindingIsGatheredWithWhereItCameFrom() { val e = Space("M", emptyList(), emptyList()); val s = e.gather("folio://stroke/s1" to "why?", listOf("folio://excerpt/xa" to "A", "folio://excerpt/xb" to "B", "folio://excerpt/xa" to "A"), "It fades."); assertEquals(4, s.cards.size); assertEquals(listOf("asked here", "cited for this", "cited for this"), s.lines.map { it.why }); val t = s.gather("folio://stroke/s1" to "why?", listOf("folio://excerpt/xa" to "A"), "Another."); assertEquals(5, t.cards.size); assertEquals(5, t.lines.size); assertEquals(t, newSpace("M", "P", false).with(t).space()) }
    @Test fun aListOfNotesSaysWhatABoardHolds() { assertEquals("5 cards: It fades: within a [week], Paper A, p. 2, Paper B, p. 1", board().first.gist()); assertEquals("An empty board", newSpace("x", "P", false).gist()); assertNull(draft.gist()); assertTrue(prediction("It will fade.", "", "", emptyList(), listOf("folio://doc/pa" to "Paper A"), null, LocalDate.of(2026, 12, 20), "P", false).gist() == "Closed until you open it: It will fade."); assertTrue(ownTag("folio-space") && ownTag("folio-practice") && !ownTag("memory")) }

    @Test fun headingsAndGapsThePersonTypedStayToo() {
        val (d, s) = board(); val typed = d.copy(text = d.text + "\n# My conclusions\nFirst thought.\n\nSecond thought.\n"); val again = typed.with(s.move("c1", 7, 7))
        assertTrue("# My conclusions\nFirst thought.\n\nSecond thought." in again.text, again.text); assertEquals(d.space()!!.title, again.space()!!.title); assertEquals(again.text, again.with(again.space()!!).text)
    }
}
