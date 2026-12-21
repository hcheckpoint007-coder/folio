package studio.folio.tablet

import folio.Doc
import folio.Excerpt
import folio.Kind
import folio.Sample
import folio.Stroke
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** The five returns of Catch me up, each on its own kind of note, with no model. One working example never stands in for another. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class CatchUpContextsTest : WindowWalk() {
    private fun Walk.note(d: Doc) { on { create(d) }; until("the note") { doc.title == d.title }; until("saved") { stored() } }

    @Test fun aProofResumesAtTheStepWithoutTheAnswer() = walk {
        note(Doc(title = "Proof", kind = Kind.DRAFT, text = "Solve\n2x + 3 = 11\n2x = 14\nx = 7"))
        on { leaveCheckpoint(); catchUp() }; sees("Resume at “2x = 14”")
        assertFalse(on { texts().any { "x = 4" in it } }); sees("No changes found since you last reviewed.")
    }

    @Test fun aPaperQuestionIsFoundAfterThePagesAreReordered() = walk {
        val src = folio.uid(); val ids = (1..5).map { folio.uid() }; val (a, b, c, d, e) = ids
        val ex = listOf(Excerpt(sourceId = src, hash = "", page = 2, label = "p3", rects = emptyList(), quote = "Effects faded after a week", comment = "Why only a week?"),
            Excerpt(sourceId = src, hash = "", page = 4, label = "p5", rects = emptyList(), quote = "Sample of 40 students"))
        note(Doc(title = "Paper", kind = Kind.NOTE, pages = 5, pageIds = ids, excerpts = ex))
        on { gotoPage(4) }; until("page 5") { page == 4 }; on { leaveCheckpoint() }
        on { edit(doc.copy(pageIds = listOf(e, c, a, b, d), excerpts = listOf(ex[0].copy(page = 1), ex[1].copy(page = 0)))) }; until("saved") { stored() }
        on { catchUp() }; sees("Unanswered on page 2: “Why only a week?”"); tap("Unanswered on page 2: “Why only a week?”")
        until("the page that holds the question") { page == 1 && doc.pageIds[page] == c }
    }

    @Test fun meetingNotesOpenOnlyTheOpenActions() = walk {
        note(Doc(title = "Meeting", kind = Kind.DRAFT, text = "Mira will send the draft Friday. [x] Room reserved. [ ] Attach the budget. Update — Mira will send it Monday instead."))
        on { leaveCheckpoint(); catchUp() }; sees("2 open actions:"); assertFalse(on { texts().any { it.startsWith("2 open actions:") && "Room reserved" in it } })
        on { sheets.toList().forEach { it.dismiss() }; catchUp() }; sees("2 open actions:")
        tap(on { texts().first { it.startsWith("2 open actions:") } }); sees("Made on this tablet from your words")
    }

    @Test fun aDraftShowsTheSourceThatChangedUnderIt() = walk {
        on { store.save(Doc(id = "src1", title = "Study notes", kind = Kind.DRAFT, text = "Retrieval practice improved recall by 14 percentage points.")) }
        note(Doc(title = "Essay", kind = Kind.DRAFT, text = "Retrieval practice improved recall by 14 points (folio://doc/src1), so we should\n\nUse it daily in every class, and then we can plan the next step and"))
        Thread.sleep(50); on { leaveCheckpoint() }; Thread.sleep(50)
        on { store.save(store.get("src1")!!.copy(text = "Retrieval practice improved recall by 4 percentage points.")) }
        on { catchUp() }; sees("“Study notes” changed under your sentence"); sees("You stopped mid-paragraph")
        tap(on { texts().first { it.startsWith("“Study notes” changed") } }); sees("Retrieval practice improved recall by 4 percentage points.")
    }

    @Test fun aSketchIsReturnedToWithoutBeingNamed() = walk {
        val ink = (1..5).map { k -> Stroke(id = "s$k", page = 0, order = k.toLong(), group = "drawing", samples = (0..10).map { Sample(500f + it * 6f + k * 4f, 700f + it * 5f, it * 8L) }) }
        note(Doc(title = "Sketch", kind = Kind.NOTE, strokes = ink))
        on { leaveCheckpoint(); catchUp() }; sees("You were drawing on page 1: 5 strokes together.")
        tap("Go back to that drawing")
        until("zoomed to the drawing") { val u = doc.strokes.extent(); val v = sheet.visibleBox(); v.contains(u) && v.width() < PAGE_WIDTH * .6f }
    }
}
