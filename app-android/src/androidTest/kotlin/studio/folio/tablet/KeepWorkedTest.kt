package studio.folio.tablet

import android.widget.EditText
import folio.Doc
import folio.Kind
import folio.answer.Act
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** What Solve, Graph and Check my work found goes into the note it was opened from: whole, once, as one step, and never over a note that changed. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class KeepWorkedTest : WindowWalk() {
    private fun Walk.note(text: String = "Homework") { on { create(Doc(title = "Synthetic", kind = Kind.DRAFT, text = text)) }; until("the note") { doc.title == "Synthetic" } }
    private fun Walk.offered() = on { texts().any { it == "Keep in note" } }
    private fun Walk.count(what: String) = on { doc.text.split(what).size - 1 }

    @Test fun aResultIsKeptOnceAndOneUndoTakesItOut() = walk {
        note(); on { workLocally(Act.SOLVE, listOf("2x + 3 = 7"), doc) }
        tap("Keep in note")
        until("the result") { "2x + 3 = 7\nx = 2. Check by substitution" in doc.text }
        assertTrue(on { doc.text }, on { doc.text.startsWith("Homework\n\nSolve · worked out on this tablet\n") })
        tap("Keep in note"); assertEquals("Not twice", 1, count("Solve · worked out on this tablet"))
        until("saved") { store.get(doc.id)?.text == doc.text }
        on { sheets.toList().forEach { it.dismiss() } }; on { workLocally(Act.SOLVE, listOf("2x + 3 = 7"), doc) }
        tap("Keep in note"); assertEquals("Not twice after opening again", 1, count("Solve · worked out on this tablet"))
        on { sheets.toList().forEach { it.dismiss() }; undo() }
        assertEquals("Homework", on { doc.text })
    }

    @Test fun whatCouldNotBeReadIsNeverOffered() = walk {
        note(); on { workLocally(Act.SOLVE, listOf("2x + 3 = 7"), doc) }; assertTrue(offered())
        for (wrote in listOf("2x + = 7", "2x + 3 = 7\n2x + = 7", "")) { on { views().filterIsInstance<EditText>().last().setText(wrote) }; assertFalse("“$wrote”", offered()) }
        on { views().filterIsInstance<EditText>().last().setText("x + 1 = 3") }; tap("Keep in note")
        until("what was corrected by hand") { "x + 1 = 3\nx = 2." in doc.text }; assertEquals(0, count("2x"))
    }

    @Test fun aNoteThatChangedOrIsGoneIsLeftAlone() = walk {
        note(); on { workLocally(Act.SOLVE, listOf("2x + 3 = 7"), doc); edit(doc.copy(text = "Homework for Monday")) }
        tap("Keep in note"); assertEquals("Homework for Monday", on { doc.text })
        on { sheets.toList().forEach { it.dismiss() } }; until("saved") { store.get(doc.id)?.text == "Homework for Monday" }
        on { workLocally(Act.SOLVE, listOf("2x + 3 = 7"), doc); store.save(store.get(doc.id)!!.copy(deleted = true)) }
        tap("Keep in note"); assertEquals("Homework for Monday", on { doc.text })
    }

    @Test fun aGraphKeepsItsEquationAndFindingsAndAnUndecidedStepSaysSo() = walk {
        note(); on { workLocally(Act.GRAPH, listOf("y = x² + 2x + 1"), doc) }; tap("Keep in note")
        until("the findings") { "Graph · worked out on this tablet\ny = x² + 2x + 1\n" in doc.text && "Its turning point is (−1, 0)" in doc.text }
        on { sheets.toList().forEach { it.dismiss() } }
        on { workLocally(Act.CHECK_WORK, listOf("x^3 = 8", "x = 2"), doc) }; tap("Keep in note")
        until("the check") { "x^3 = 8\nx = 2\nFolio cannot tell whether line 2 follows from line 1." in doc.text }
    }

    @Test fun withoutANoteNothingIsOffered() = walk {
        note(); on { workLocally(Act.SOLVE, listOf("2x + 3 = 7")) }; sees("x = 2. Check by substitution"); assertFalse(offered())
    }
}
