package folio.research

import folio.*
import folio.fixtures.ResearchFixture as F
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class WorkspaceTest {
    private fun <T> library(run: (Store, F.Library) -> T): T { var out: T? = null
        profiles { home -> Store(File(home, "lib")).use { s -> out = run(s, F.build(s, loseFile = false)) } }
        @Suppress("UNCHECKED_CAST") return out as T }

    @Test fun templatesAreDataOnlyWithFreshIdsAndTheSectionsTheBriefNames() {
        val a = ResearchTemplate.PAPER_REVIEW.create("Garden study"); val b = ResearchTemplate.PAPER_REVIEW.create("Garden study")
        assertNotEquals(a.id, b.id)
        for (h in listOf("Source", "Question", "Method", "Result", "Limitation", "Next action")) assertTrue("## $h" in a.text, h)
        for (h in listOf("Claim", "Evidence", "Objection", "Response")) assertTrue("## $h" in ResearchTemplate.DRAFT_OUTLINE.create("X").text, h)
        assertEquals(Kind.DRAFT, ResearchTemplate.DRAFT_OUTLINE.kind)
        for (t in ResearchTemplate.entries) {
            val text = t.create("X").text
            assertFalse(text.contains("<script", true) || text.contains("folio://"), "no script and no link without a real document: $t")
        }
    }

    @Test fun aComparisonQuotesSupportAndConflictForTheClaimAndNeverAPrivatePaper() = library { store, _ ->
        val docs = store.list()
        val doc = ResearchTemplate.COMPARISON.create(F.GARDEN, claim = F.CLAIM, projectDocs = docs)
        val (support, conflict) = doc.text.substringAfter("## Supporting").split("## Conflicting")
        assertTrue("folio://excerpt/fx-a1" in support, support); assertTrue("folio://excerpt/fx-b1" in conflict, conflict)
        val hidden = docs.map { if (it.id == F.PAPER_B) it.copy(localOnly = true) else it }
        assertFalse("fx-b1" in ResearchTemplate.COMPARISON.create(F.GARDEN, claim = F.CLAIM, projectDocs = hidden).text, "a shared note never quotes a private paper")
        val review = ResearchTemplate.PAPER_REVIEW.create(F.GARDEN, paper = store.get(F.PAPER_A))
        assertTrue("folio://doc/${F.PAPER_A}" in review.text, "a review made from an open paper links that paper")
    }

    @Test fun theQueueFindsQuestionsUncitedClaimsAndConflictsAndForgetsWhatWasResolved() = library { store, _ ->
        store.save(Doc(id = "q", title = "Open questions", text = "- [ ] Check the 2019 counts\n- [x] Done already\nDo feeders matter in winter?\n# Is this a heading?\n> Is this quoted?\n"))
        val items = reviewQueue(store.list())
        val questions = items.filter { it.kind == ReviewKind.QUESTION && it.doc.id == "q" }.map { it.text }
        assertEquals(listOf("Check the 2019 counts", "Do feeders matter in winter?"), questions)
        assertTrue(items.any { it.kind == ReviewKind.CONFLICT && it.excerptId == "fx-b1" } && items.any { it.kind == ReviewKind.CONFLICT && it.excerptId == "fx-a1" })
        assertTrue(items.any { it.kind == ReviewKind.UNCITED && it.doc.id == F.DRAFT } || uncitedAssertions(store.get(F.DRAFT)!!.text).isEmpty())
        val first = items.first { it.doc.id == "q" }
        val after = reviewQueue(store.list(), setOf(first.key))
        assertFalse(after.any { it.key == first.key }); assertEquals(items.size - 1, after.size)
        // Editing elsewhere in the note keeps the resolution attached to its item.
        store.save(store.get("q")!!.copy(text = "New first line\n" + store.get("q")!!.text), store.get("q")!!)
        assertFalse(reviewQueue(store.list(), setOf(first.key)).any { it.key == first.key })
    }
}
