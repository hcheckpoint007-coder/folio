package studio.folio.tablet

import android.widget.CheckBox
import android.widget.EditText
import folio.Doc
import folio.Kind
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Ask once, correct once on saved cards: the contradiction is asked about, one field is refused, stale cards are never written. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class CardsFollowUpTest : WindowWalk() {
    private val deck = "> Made on this tablet from “Physics”, without an AI.\n\n" +
        "Q: Can you tell me what Newton's second law says (the one about force)?\nA: F = ma — force equals mass times acceleration, which means heavier things need more force\nFrom: Physics · “F = ma”\n\n" +
        "Q: In your own words, what is the unit of force?\nA: The newton (N) — named after Isaac Newton, who described motion\n\n" +
        "Q: Please define velocity.\nA: Speed in a given direction — it has both size and direction\n"
    private val ask = "Make these three cards shorter, keep the formula, change just the second answer."

    @Test fun askedOnceThenEachFieldChosenAndStaleRefused() = walk {
        on { create(Doc(title = "Cards · Physics", kind = Kind.DRAFT, tags = listOf(CARDS), text = deck, project = "Trip")) }; until("the deck") { doc.title == "Cards · Physics" }
        on { changeCards() }; on { views().filterIsInstance<EditText>().last().setText(ask) }; tap("Show the changes")
        sees("Shorten only the question text"); tap("Questions only, and the named answer")
        sees("Now: What Newton's second law says?"); sees("Now: The newton (N)"); sees("Left as they are:")
        on { views().filterIsInstance<CheckBox>().first { it.contentDescription == "Change Card 3 question" }.isChecked = false }
        tap("Keep selected")
        until("changed") { doc.text.contains("Q: What Newton's second law says?") && doc.text.contains("A: The newton (N)\n") }
        val t = on { doc.text }
        assertTrue(t, "Q: Please define velocity." in t && "A: F = ma — force equals mass" in t && "From: Physics · “F = ma”" in t)
        // The cards change after the changes are shown: nothing is applied.
        on { changeCards() }; on { views().filterIsInstance<EditText>().last().setText("make the questions shorter") }; tap("Show the changes"); sees("would change")
        on { edit(doc.copy(text = doc.text.replace("Q: Please define velocity.", "Q: Please define velocity, in my words."))) }
        tap("Keep selected"); sees("These cards changed after the changes were shown.")
        assertTrue(on { doc.text }.contains("Q: Please define velocity, in my words."))
    }
}
