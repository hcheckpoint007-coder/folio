package studio.folio.tablet

import android.widget.EditText
import android.widget.SeekBar
import android.view.accessibility.AccessibilityNodeInfo
import folio.Doc
import folio.Kind
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Everyday notes and the workflows beside them, as a person uses them with no model and no network. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class EverydayTest : WindowWalk() {
    private val messy = "Mira will send the draft Friday. Could Dev review it? Do not book flights. Update — Mira will send it Monday instead. [x] Room reserved. [ ] Attach the budget."
    private fun Walk.draft(title: String, text: String) { on { create(Doc(title = title, kind = Kind.DRAFT, text = text, project = "Trip")) }; until("the note") { doc.title == title } }

    @Test fun aChecklistIsReviewedKeptOnceAndTakenBack() = walk {
        draft("Planning", messy)
        on { makeChecklist(doc.studyText(), doc) }
        sees("Made on this tablet from your words"); sees("Question, not a task"); sees("Not to be done"); sees("Agreed · due Friday → Monday")
        assertTrue(on { views().filterIsInstance<EditText>().any { it.text.toString() == "Mira" } })
        on { views().filterIsInstance<EditText>().first { it.text.toString() == "Attach the budget" }.setText("Attach the final budget") }
        tap("Keep"); until("kept") { doc.text.contains("Checklist from this page") }
        val kept = on { doc.text }
        assertTrue(kept, "- [ ] send the draft · owner: Mira · due: Monday" in kept && "- [x] Room reserved" in kept && "- [ ] Attach the final budget" in kept)
        assertFalse(kept, "Dev" in kept.substringAfter("Checklist from this page") || "flights" in kept.substringAfter("Checklist from this page"))
        // Again over the same words: nothing is added twice.
        on { makeChecklist(messy, doc) }; sees("were kept here before and stay as they are"); sees("0 new rows")
        on { sheets.lastOrNull()?.dismiss() }
        tap("Undo"); until("taken back") { !doc.text.contains("Checklist from this page") }
    }

    @Test fun theDetailIsFoundInOrderAndOpened() = walk {
        on { store.save(Doc(id = "q1", title = "Quote", kind = Kind.DRAFT, project = "Trip", text = "12 March: Seaview hotel quoted ₹4,000 per night.")) }
        draft("Later quote", "Seaview hotel price changed on 19 March to Rs 4600 per night.")
        on { findDetail("hotel price before it changed") }; tap("Searching “Later quote” · tap to search all notes")
        sees("These passages give different amounts, in the order the notes date them:"); sees("Amount: ₹4,000"); sees("Amount: ₹4,600")
        on { findDetail("4k hotel") }; tap("Searching “Later quote” · tap to search all notes"); sees("Read as: 4k → ₹4,000")
    }

    @Test fun catchMeUpSaysWhereTheChangeAndTheNextStep() = walk {
        draft("Trip budget", "Travel budget\nSeaview hotel: ₹4,000 per night for 3 nights\n- [ ] Review the revised total\n")
        until("saved") { stored() }; on { leaveCheckpoint() }
        on { edit(doc.copy(text = doc.text.replace("₹4,000", "₹4,600"))) }; until("saved") { stored() }
        on { catchUp() }
        sees("The amount changed from ₹4,000 to ₹4,600. For 3 nights the total increases by ₹1,800.")
        sees("Next: Review the revised total"); sees("Suggested from: a changed amount.")
        tap("Mark reviewed"); on { catchUp() }; sees("No changes found since you last reviewed.")
    }

    @Test fun anExamPlanFitsTheMinutesAndTheRateIsPlayedOut() = walk {
        draft("Calculus", "# Limits\n# Derivatives\n# Integrals\n")
        on { examPlan() }; sees("Limits")
        on { views().filterIsInstance<EditText>().first { it.text.toString() == "120" }.setText("90") }
        tap("Make the plan"); sees("Total 90 of 90 minutes."); sees("Recall: answer from memory")
        on { animateRate(3.0, 6.0) }; sees("visits = 3 × 6 = 18")
        on { views().filterIsInstance<SeekBar>().last().performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null) }
        sees("minute 6: 18 visits")
    }

    @Test fun notesAreConnectedBothWaysAndTheLinkCanBeTakenAway() = walk {
        on { store.save(Doc(id = "after1", title = "Afternoon count", kind = Kind.DRAFT, project = "Trip", text = "Afternoon visits to the feeder were one per minute.")) }
        draft("Feeder", "The feeder receives three visits per minute in the morning.")
        on { connectNotes() }; sees("Afternoon count"); sees("Shared: ")
        tap("Link both ways"); tap("Link"); until("linked") { doc.text.contains("folio://doc/after1") && store.get("after1")!!.text.contains("folio://doc/${doc.id}") }
        on { connectNotes() }; sees("already linked"); tap("Remove link")
        until("unlinked") { !doc.text.contains("folio://doc/after1") && !store.get("after1")!!.text.contains("folio://doc/${doc.id}") }
    }

    @Test fun teachOrganizeCleanAndPresent() = walk {
        draft("Feeder study", "#Feeder  \nThe feeder receives three visits per minute.\n*   Most visits come in the morning.\n# Method\nCount visits for one hour each day.")
        on { teachMe() }; sees("Read"); tap("Hide it and recall"); sees("____")
        on { views().filterIsInstance<EditText>().last().setText("three") }; tap("Check"); sees("Yes: three.")
        on { sheets.forEach { it.dismiss() } }
        on { organizeNotebook() }; sees("Every page of “Feeder study” appears once, in its own order"); on { sheets.forEach { it.dismiss() } }
        on { makeProfessional() }; sees("Every word is kept, in the same order."); tap("Keep as a copy")
        until("a clean copy") { store.list().any { it.title == "Feeder study · clean copy" && it.text.startsWith("# Feeder\n") } }
        assertEquals("the original is unchanged", "#Feeder  ", on { doc.text.lines().first() })
        on { sheets.forEach { it.dismiss() } }
        on { makePresentation() }; sees("2 slides from the headings"); tap("Present"); sees("1 of 2"); tap("Next"); sees("2 of 2")
    }

    @Test fun quotesAreComparedOnlyWhenTheyAreTheSameThing() = walk {
        on { store.save(Doc(id = "h1", title = "Seaview", kind = Kind.DRAFT, project = "Trip", text = "12 March: Seaview hotel quote ₹4,000 per night.")) }
        on { store.save(Doc(id = "h2", title = "Hilltop", kind = Kind.DRAFT, project = "Trip", text = "13 March: Hilltop hotel quote ₹4,600 per night.")) }
        draft("Plans", "Which hotel?")
        on { findDetail("hotel quote") }; tap("Searching “Plans” · tap to search all notes")
        sees("These quotes are for different places: "); sees("Choose one. No difference is worked out until you do.")
        assertTrue(on { texts().any { "different places" in it && "Seaview" in it && "Hilltop" in it } }); assertFalse(on { texts().any { "These passages give different amounts" in it } })
        assertFalse(on { texts().any { "₹600" in it } })
        on { sheets.toList().forEach { it.dismiss() }; store.save(store.get("h2")!!.copy(text = "19 March: Seaview hotel quote is ₹13,800 for 3 nights.")) }
        on { findDetail("hotel quote") }; tap("Searching “Plans” · tap to search all notes")
        sees("Same place, per night: ₹4,000 → ₹13,800 (per stay). Per night up ₹600 · for 3 nights ₹1,800.")
    }
}
