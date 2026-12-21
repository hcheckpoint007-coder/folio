package studio.folio.tablet

import android.widget.CheckBox
import android.widget.EditText
import folio.Doc
import folio.Kind
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** One correction reviewed everywhere, and the mind map made without a model, as a person uses them with no model and no network. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class CorrectionTest : WindowWalk() {
    private val plan = "Print 15 copies at ₹8 each\nRoom 15"
    private fun Walk.text(title: String) = on { store.list().single { it.title == title && !it.deleted }.text }

    @Test fun fifteenBecomesTwelveEverywhereItWasUsedAndTheRoomStays() = walk {
        on { create(Doc(title = "Print job", kind = Kind.DRAFT, text = plan, project = "Trip")) }; until("the note") { doc.title == "Print job" }
        until("saved") { stored() }; on { leaveCheckpoint() }
        // A slide, a practice card, a checklist row and a total, each made by Folio from the line.
        on { makePresentation() }; tap("Keep the deck"); until("slides") { store.list().any { it.title == "Slides · Print job" } }
        on { sheets.toList().forEach { it.dismiss() } }
        on { keepDeck("Cards · Print job", "Q: How many copies are printed?\nA: 15\nFrom: Print job · “Print 15 copies at ₹8 each”", doc) }
        until("cards") { store.list().any { it.title == "Cards · Print job" } }
        on { makeChecklist("Print 15 copies at ₹8 each", doc) }; tap("Keep"); until("row") { doc.text.contains("Checklist from this page") }
        on { workOutTotal() }; until("total") { doc.text.contains("15 × ₹8 = ₹120") }
        assertEquals(listOf("Checklist row", "Practice card", "Slide", "Total"), on { val copies = folio.correct.Quantities.of(doc.numberText()).first { it.line == 0 }.key
            useBook.all().filter { it.from.doc == doc.id && it.from.key == copies }.map { it.label }.sorted() })
        // The slide line “Room 15” is linked to the room, never to the copies.
        assertEquals(listOf("Slide"), on { val room = folio.correct.Quantities.of(doc.numberText()).first { it.line == 1 }.key; useBook.all().filter { it.from.key == room }.map { it.label } })

        on { correctNumber() }; tap("15  ·  “Print 15 copies at ₹8 each”  ·  4 linked")
        on { views().filterIsInstance<EditText>().last().setText("12") }; tap("Change the plan")
        sees("4 linked uses · Review changes"); sees("Now: 12 × ₹8 = ₹96"); sees("Recalculated: ₹120 → ₹96, ₹24 less")
        sees("the other 15 on this page is not linked and stays as written")
        Thread.sleep(3500)   // let an earlier passing message fade, so the capture shows only the review
        snap("readme-correction-review")
        tap("Keep selected")
        until("kept") { doc.text.contains("Print 12 copies at ₹8 each") && doc.text.contains("12 × ₹8 = ₹96") }
        val note = on { doc.text }
        assertTrue(note, "Room 15" in note && "₹120" !in note && "- [ ] Print 12 copies" in note)
        on { sheets.toList().forEach { it.dismiss() } }; snap("readme-correction-kept")
        assertTrue("A: 15" in text("Cards · Print job")); assertTrue("Print 15 copies" in text("Slides · Print job"))
        assertEquals(setOf("Practice card", "Slide"), on { useBook.all().filter { it.review }.map { it.label }.toSet() })

        // Days later: Catch me up brings back exactly the two fields still to look at.
        on { sheets.toList().forEach { it.dismiss() }; catchUp() }; sees("2 linked items still need review"); tap("Review them")
        sees("2 linked uses · Review changes")
        // Someone rewrites the slide before Keep: nothing is applied, the person's words stay.
        on { val s = store.list().single { it.title == "Slides · Print job" }; store.save(s.copy(text = s.text.replace("Print 15 copies at ₹8 each", "Print fifteen copies (my words)"))) }
        on { views().filterIsInstance<CheckBox>().forEach { it.isChecked = true } }; tap("Keep selected")
        until("refused") { text("Slides · Print job").contains("(my words)") }
        assertTrue("A: 15" in text("Cards · Print job"))
        on { sheets.toList().forEach { it.dismiss() } }

        // One Undo takes back the number, the row and the total, and keeps what was written since.
        on { edit(doc.copy(text = doc.text.trimEnd() + "\nCall the printer\n")) }
        on { undoCorrection() }
        until("undone") { doc.text.contains("Print 15 copies at ₹8 each") && doc.text.contains("15 × ₹8 = ₹120") && doc.text.contains("Call the printer") }
        assertTrue(on { doc.text }.contains("- [ ] Print 15 copies"))
    }

    @Test fun theMindMapNeedsNoModelKeepsEveryPageAndOpensTheRightOne() = walk {
        val pages = listOf("# Study A\n## Results\nfaster recall", "## Results\nno change", "just numbers on this page", "# Study B\nmethod")
        on { create(Doc(title = "Book", kind = Kind.DRAFT, text = "", pages = 4, pageText = pages, pageIds = listOf("pa", "pb", "pc", "pd"), project = "Trip")) }
        until("the note") { doc.title == "Book" }
        on { mindMapOffline() }; sees("Outline")
        fun outline() = on { views().filterIsInstance<android.widget.TextView>().mapNotNull { it.contentDescription?.toString() }.filter { it.startsWith("Level ") } }
        assertEquals(2, outline().count { "Results" in it }); assertTrue(outline().any { "Page 3" in it })
        assertFalse("a branch cannot go into its own child", on { mapMove("pa#h0", "pa#h1") })
        on { views().first { it.contentDescription == "Move Study B up" }.performClick() }
        until("moved") { outline().indexOfFirst { "Study B" in it } < outline().indexOfFirst { "Study A" in it } }
        // Closed and opened again: the arrangement is the person's, rebuilt from the pages.
        on { sheets.toList().forEach { it.dismiss() }; mindMapOffline() }; sees("Outline")
        assertTrue(outline().indexOfFirst { "Study B" in it } < outline().indexOfFirst { "Study A" in it })
        val arranged = outline(); tap("Undo"); assertEquals("a fresh map has nothing to undo", arranged, outline())
        on { views().first { it.contentDescription == "Move Study B down" }.performClick() }; tap("Undo")
        assertTrue(outline().indexOfFirst { "Study B" in it } < outline().indexOfFirst { "Study A" in it })
        on { views().first { it.contentDescription == "Level 1, Study B, open" }.performClick() }
        until("page 4") { page == 3 && sheets.none { it.isShowing } }
    }

    @Test fun aMisreadHandwrittenQuantityIsFixedWithoutTouchingTheInk() = walk {
        fun line(g: String, y: Float, order: Long, read: String) = folio.Stroke(id = "$g$order", order = order, group = g, transcript = read,
            samples = (0..20).map { folio.Sample(120f + it * 9f, y + (it % 3) * 5f, it * 8L) })
        val ink = listOf(line("g1", 200f, 1, "Print 15 copies at ₹8 each"), line("g2", 300f, 2, "Room 15"))
        on { create(Doc(title = "Handwritten job", kind = Kind.NOTE, strokes = ink, project = "Trip")) }; until("the note") { doc.title == "Handwritten job" }
        on { workOutTotal() }; until("total") { doc.text.contains("15 × ₹8 = ₹120") }
        on { correctNumber() }; tap("15  ·  “Print 15 copies at ₹8 each”  ·  1 linked")
        sees("As read from your handwriting. The ink stays as you wrote it.")
        on { views().filterIsInstance<EditText>().last().setText("12") }; tap("Fix the reading")
        sees("1 linked use · Review changes"); tap("Keep selected")
        until("fixed") { doc.text.contains("12 × ₹8 = ₹96") }
        val now = on { doc.strokes }
        assertEquals("Print 12 copies at ₹8 each", now.single { it.group == "g1" }.transcript); assertEquals("Room 15", now.single { it.group == "g2" }.transcript)
        assertEquals("the ink itself is untouched", ink.map { it.samples }, now.map { it.samples })
    }
}
