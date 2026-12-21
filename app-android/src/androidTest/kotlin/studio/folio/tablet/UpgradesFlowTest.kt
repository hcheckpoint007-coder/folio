package studio.folio.tablet

import android.widget.EditText
import folio.Doc
import folio.Kind
import folio.Sample
import folio.Stroke
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** The outcome each of the seven earlier screens must reach on the tablet, beyond keeping what it was given. No model, no network. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class UpgradesFlowTest : WindowWalk() {
    private fun Walk.draft(title: String, text: String, more: (Doc) -> Doc = { it }) { on { create(more(Doc(title = title, kind = Kind.DRAFT, text = text, project = "Trip"))) }; until("the note") { doc.title == title } }
    private fun Walk.type(hint: String, text: String) = on { views().filterIsInstance<EditText>().first { it.contentDescription == hint || it.hint?.toString() == hint }.setText(text) }
    private fun Walk.press(description: String) = on { views().first { it.contentDescription == description }.performClick() }

    @Test fun examConnectionsAndAnimation() = walk {
        draft("Calculus", "# Limits\n# Derivatives\n# Integrals\n# Series\n")
        on { examPlan() }; tap("Make the plan"); tap("Less time now…")
        type("Minutes left now", "40"); press("Limits: To do"); press("Derivatives: To do"); press("Derivatives: Done")
        tap("Make the new plan"); sees("min · Derivatives"); sees("Did not fit: Series.")
        on { sheets.toList().forEach { it.dismiss() } }
        on { store.save(Doc(id = "decoy1", title = "Calculus", kind = Kind.DRAFT, project = "Trip", text = "Mira likes green tea in the morning.")) }
        draft("Mira", "Mira will send the draft budget on Monday.")
        on { connectNotes() }; sees("No other note here shares uncommon words with this one.")
        on { sheets.toList().forEach { it.dismiss() }; animateRate(3.0, 6.0) }; sees("visits = 3 × 6 = 18")
        type("Visits per minute", "4"); type("Minutes", "5"); sees("(all 5 minutes: 20)")
        on { sheets.toList().forEach { it.dismiss() }; animateTank() }; sees("(empty after 15 minutes)")
        type("Litres per minute", "6"); sees("(empty after 10 minutes)")
    }

    @Test fun teachingHintsDifferAndTransfer() = walk {
        draft("Feeder facts", "The feeder receives three visits per minute.")
        on { teachMe() }; tap("Hide it and recall")
        on { views().filterIsInstance<EditText>().last().setText("two") }; tap("Check"); sees("It starts with")
        val first = on { texts().first { it.startsWith("It starts with") } }
        on { views().filterIsInstance<EditText>().last().setText("four") }; tap("Check"); sees("letters:")
        assertFalse(on { texts().any { it == first } })
        on { views().filterIsInstance<EditText>().last().setText(on { texts().first { it.endsWith("letters: t _ _ _ _") }.let { "three" } }) }
        tap("Check"); sees("Yes: three."); sees("At that rate, how many visits in 4 minutes?")
        type("Transfer answer", "12"); tap("Check"); sees("Right: 12.")
    }

    @Test fun organizingFormattingAndSlides() = walk {
        draft("Book", "", { it.copy(pages = 3, pageText = listOf("# A\nsee folio://doc/x1", "b first", "# B\nend"), pageIds = listOf(folio.uid(), folio.uid(), folio.uid())) })
        on { organizeNotebook() }; sees("Links on this page:"); tap("Keep the index as a note")
        until("index") { store.list().any { it.title == "Index · Book" } }
        val idx = on { store.list().single { it.title == "Index · Book" }.text }
        assertTrue(idx, "links to folio://doc/x1" in idx && "#${on { doc.pageIds[0] }}" in idx)
        on { sheets.toList().forEach { it.dismiss() } }

        val ink = listOf(Stroke(id = "k1", page = 0, order = 1, samples = listOf(Sample(10f, 10f), Sample(40f, 40f, 8))))
        draft("Report", "Feeder study\n\nThe feeder receives visits.\n\nMethod\n\nCount for one hour.\n![chart](folio://img/1)\n", { it.copy(strokes = ink) })
        on { makeProfessional() }; sees("2 headings made visible"); tap("Keep as a copy")
        until("copy") { store.list().any { it.title == "Report · clean copy" } }
        val copy = on { store.list().single { it.title == "Report · clean copy" } }
        assertTrue(copy.text, copy.text.startsWith("# Feeder study\n") && "## Method" in copy.text && "![chart](folio://img/1)" in copy.text)
        assertEquals(ink.map { it.samples }, copy.strokes.map { it.samples })
        on { sheets.toList().forEach { it.dismiss() } }

        draft("Talk", "# Feeder\n- three visits\n# Method\n- count")
        on { makePresentation() }; press("Move slide 2 up"); tap("Keep the deck")
        until("deck") { store.list().any { it.title == "Slides · Talk" } }
        on { sheets.toList().forEach { it.dismiss() }; open(store.list().single { it.title == "Slides · Talk" }) }; until("deck open") { doc.title == "Slides · Talk" }
        on { makePresentation() }; sees("2 slides from this saved deck")
        assertEquals("Method", on { views().filterIsInstance<EditText>().first { it.contentDescription == "Slide 1 title" }.text.toString() })
        type("Slide 2 title", "Feeder visits"); tap("Save changes")
        until("saved") { doc.text.contains("# Feeder visits") && doc.text.indexOf("# Method") < doc.text.indexOf("# Feeder visits") && doc.text.contains("Source: Talk") }
    }
}
