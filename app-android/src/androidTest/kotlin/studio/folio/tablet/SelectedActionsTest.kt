package studio.folio.tablet

import android.widget.EditText
import folio.Doc
import folio.Hand
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A selection offers three things worth doing with what it is, and More. An equation offers Explain, Solve and Graph; Solve and Graph work on this tablet
 * with exact fractions and send nothing. Working with a mistake offers Check my work, which names the first step that does not follow and keeps the answer back.
 */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class SelectedActionsTest : WindowWalk() {
    private fun Walk.note(lines: List<String>) {
        on { create(Doc(title = "Synthetic", strokes = lines.flatMapIndexed { i, l -> Hand.write("line ${i + 1}", 60f, 120f + 70f * i, 3f, "l$i").let { s -> s.mapIndexed { n, st -> if (n == 0) st.copy(transcript = l) else st } } })) }
        until("the note") { doc.title == "Synthetic" }
    }

    @Test fun anEquationOffersExplainSolveAndGraphAndSolvesHere() = walk {
        note(listOf("y = x² + 2x + 1"))
        on { selection(doc.strokes) }
        for (a in listOf("Explain", "Solve", "Graph")) sees(a)
        assertFalse("Ask and Link wait under More", on { texts().any { it == "Link" } })
        snap("selected-equation")
        tap("Solve")
        until("read beside it") { views().any { it is EditText && it.text.toString() == "y = x² + 2x + 1" } }
        sees("(x + 1)²"); sees("x = −1 (a double root"); sees("Its turning point is (−1, 0)")
        snap("selected-solved")
    }

    @Test fun aWrongStepIsFoundAndTheAnswerKeptBack() = walk {
        note(listOf("2(x + 3) = 10", "2x + 3 = 10"))
        on { selection(doc.strokes) }
        for (a in listOf("Check my work", "Give a hint", "Find mistakes")) sees(a)
        tap("Check my work")
        sees("Line 2 does not follow from line 1.")
        assertFalse("the hint gives no answer", on { texts().any { "x = 2" in it || "2x + 6" in it } })
        // Corrected by hand beside the ink, it follows.
        on { views().filterIsInstance<EditText>().last().setText("2(x + 3) = 10\n2x + 6 = 10") }
        sees("Each line follows from the one before.")
        // A step with no exact check is neither right nor wrong.
        on { views().filterIsInstance<EditText>().last().setText("x^3 = 8\nx = 2") }
        sees("Folio cannot tell whether line 2 follows from line 1.")
    }

    @Test fun whatFolioCannotTellThePersonCanSay() = walk {
        note(listOf(""))
        on { selection(doc.strokes) }
        for (a in listOf("Convert to text", "Organize", "Explain")) sees(a)
        tap("More selection actions"); tap("This is… (handwriting)"); tap("Equation")
        for (a in listOf("Explain", "Solve", "Graph")) sees(a)
    }
}
