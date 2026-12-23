package studio.folio.tablet

import android.widget.EditText
import folio.Doc
import folio.Kind
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Flashcards and Test me as a person uses them, with no model connected: made here, changed, saved, studied, asked, hinted, marked and reviewed. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class StudyPanelsTest : WindowWalk() {
    private val words = "The feeder receives three visits per minute. Retrieval: recalling something from memory without looking.\n2(x + 3) = 10"
    private fun Walk.note() { on { create(Doc(title = "Feeder study", kind = Kind.DRAFT, text = words)) }; until("the note") { doc.title == "Feeder study" } }

    @Test fun flashcardsAreMadeHereChangedAndSavedWithTheirSource() = walk {
        note(); on { assertTrue("no model in this test", directAI.choices().isEmpty()) }
        on { flashcardsFrom(doc.studyText(), doc) }
        sees("made on this tablet from your words"); sees("The feeder receives ____ visits per minute."); sees("From Feeder study")
        assertFalse("no AI offered without a connection", on { texts().any { it == "Make more with AI" } })
        on { views().filterIsInstance<EditText>().first { it.text.toString() == "three" }.setText("three (each minute)") }
        tap("Add a card")
        on { views().filterIsInstance<EditText>().filter { it.text.isEmpty() }.let { e -> e[0].setText("Who keeps the feeder?"); e[1].setText("The school") } }
        tap("Save deck")
        until("a deck") { store.list().any { it.title == "Cards · Feeder study" && CARDS in it.tags } }
        val deck = on { store.list().first { it.title == "Cards · Feeder study" }.text }
        assertTrue("says truthfully no AI made it: $deck", "without an AI" in deck && "AI ·" !in deck)
        assertTrue(deck, "A: three (each minute)" in deck && "Q: Who keeps the feeder?" in deck && "From: Feeder study" in deck && "Q: Solve 2(x + 3) = 10\nA: x = 2" in deck)
        tap("Study now"); sees("Show answer")
    }

    @Test fun testMeHintsMarksHonestlyAndReviewsMistakes() = walk {
        note(); on { testMe(doc.studyText(), doc) }
        sees("How hard?"); tap("Hard · write the answer")
        sees("marked on this tablet")
        // The working question comes first: wrong working names the line, the hint comes before any answer.
        sees("Solve 2(x + 3) = 10")
        on { views().filterIsInstance<EditText>().last().setText("2x + 3 = 10") }; tap("Check"); sees("Line 1 does not follow yet.")
        tap("Hint"); sees("1. Expand the brackets first.")
        on { views().filterIsInstance<EditText>().last().setText("2x + 6 = 10\n2x = 4\nx = 2") }; tap("Check"); sees("Right. Worked on this tablet")
        tap("Next question"); sees("The feeder receives ____ visits per minute.")
        on { views().filterIsInstance<EditText>().last().setText("four") }; tap("Check"); sees("Not yet.")
        on { views().filterIsInstance<EditText>().last().setText("3") }; tap("Check"); sees("Right. From your note:")
        while (on { texts().any { it == "Next question" } }) { tap("Next question"); if (on { texts().any { it == "Show the answer" } }) tap("Show the answer") }
        tap("See how it went"); sees("right"); sees("Marked on this tablet by rules, not by an AI."); sees("To look at again")
        tap("Start again"); sees("Last time:")
    }

    @Test fun aStepFolioCannotCheckIsNoTryAndNoMistake() = walk {
        on { create(Doc(title = "One equation", kind = Kind.DRAFT, text = "x + 1 = 3")) }; until("the note") { doc.title == "One equation" }
        on { testMe(doc.studyText(), doc) }; tap("Hard · write the answer"); sees("Solve x + 1 = 3")
        on { views().filterIsInstance<EditText>().last().setText("x^3 = 8\nx = 2") }; tap("Check")
        sees("Folio cannot tell whether line 1 follows"); assertFalse("It is not called wrong", on { texts().any { "Not yet" in it } })
        on { views().filterIsInstance<EditText>().last().setText("x = 2") }; tap("Check"); sees("Right. Worked on this tablet")
        // Right at the first try that counted, so nothing is left to look at again.
        tap("See how it went"); sees("1 of 1 right"); assertFalse(on { texts().any { it == "To look at again" } })
    }
}
