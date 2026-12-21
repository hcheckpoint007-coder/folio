package folio.research

import folio.*
import folio.fixtures.ResearchFixture as F
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** F3 on the shared research fixture: the original paper, its revised edition (same DOI, pages renumbered) and a misleading title. */
class VersionsTest {
    private fun <T> library(run: (Store, F.Library) -> T): T { var out: T? = null
        profiles { home -> Store(File(home, "lib")).use { s -> out = run(s, F.build(s, loseFile = false)) } }
        @Suppress("UNCHECKED_CAST") return out as T }
    private val revisedLabel: (Int) -> String = { if (it == 0) "i" else (100 + it).toString() }

    @Test fun aRevisedEditionIsSuggestedByItsDoiButATitleAloneNeverIs() = library { store, lib ->
        val original = lib[F.PAPER_A]
        val lookalike = store.save(original.copy(id = "fx-lookalike", title = original.title, source = Source(author = "Someone, Else", date = "2026"),
            excerpts = emptyList(), pdfHash = store.putBlob("%PDF-1.4 a different paper with the same title".byteInputStream()))).doc
        val found = versions(original, store.list())
        assertEquals(listOf(F.REVISED_A), found.map { it.other.id }, "same DOI found; same title with another DOI not")
        val match = found.single()
        assertEquals(VersionKind.SAME_WORK, match.kind); assertTrue(match.reason.contains(F.DOI_A), match.reason)
        assertTrue(match.differences.any { it.field == "Year" && it.here == "2024" && it.there == "2025" }, match.differences.toString())
        assertTrue(versions(lookalike, store.list()).isEmpty())
    }

    @Test fun anIdenticalFileIsNamedAsSuchAndAPrivateCopyIsNeverShownToASharedPaper() = library { store, lib ->
        val original = lib[F.PAPER_A]
        val copy = original.copy(id = "fx-copy", excerpts = emptyList(), source = Source())
        val private = original.copy(id = "fx-private-copy", excerpts = emptyList(), localOnly = true)
        val all = store.list() + copy + private
        val found = versions(original, all)
        assertEquals(VersionKind.IDENTICAL, found.first { it.other.id == "fx-copy" }.kind)
        assertTrue(found.none { it.other.id == "fx-private-copy" }, "a shared paper does not reveal a private duplicate")
        assertTrue(versions(private, all).any { it.other.id == F.PAPER_A }, "the private paper may see the shared one")
    }

    @Test fun papersWithoutIdentifiersAreVersionsOnlyWhenLinkedAndUnlinkingIsPerPaper() = library { _, lib ->
        val a = lib[F.MISSING]; val b = lib[F.SCAN]
        assertTrue(versions(a, listOf(a, b)).isEmpty())
        val (la, lb) = linkVersions(a, b)
        assertEquals(VersionKind.LINKED, versions(la, listOf(la, lb)).single().kind)
        assertTrue(versions(unlinkVersions(la), listOf(unlinkVersions(la), lb)).isEmpty())
        assertEquals(setOf("arxiv:2401.01234"), workKeys(Doc(kind = Kind.PDF, source = Source(url = "https://arxiv.org/abs/2401.01234v3"))))
        assertEquals(setOf("arxiv:2401.01234"), workKeys(Doc(kind = Kind.PDF, source = Source(doi = "10.48550/arXiv.2401.01234"))))
    }

    @Test fun aCitationMovesToTheRevisedEditionOnlyWhenItsQuotationIsFoundThere() = library { store, lib ->
        val original = lib[F.PAPER_A]; val revised = lib[F.REVISED_A]
        val passage = original.excerpts.first { it.id == "fx-a1" }
        val uses = citedPassages(original, store.list())
        assertTrue(uses.first { it.excerpt.id == "fx-a1" }.citedIn.any { it.id == F.DRAFT }, "the draft cites fx-a1")
        val moved = assertIs<Reattachment.Moved>(reattach(passage, original, revised, store.list(), revisedLabel))
        assertEquals(passage.page + 1, moved.passage.page, "one physical page later")
        assertEquals("102", moved.passage.label)
        assertTrue(moved.passage.rects.isEmpty(), "no rectangle crosses to a different file")
        assertEquals(revised.pdfHash, moved.passage.hash)
        val draft = moved.drafts.single { it.id == F.DRAFT }
        assertTrue("folio://excerpt/fx-a1" !in draft.text && "p. 102](folio://excerpt/${moved.passage.id})" in draft.text, draft.text)
        // Applied, the draft's sources review finds every citation resolved.
        store.save(moved.target, store.get(F.REVISED_A)!!); store.save(draft, store.get(F.DRAFT)!!)
        val review = reviewSources(store.get(F.DRAFT)!!, store.list())
        val checks = review.checks.filter { it.excerpt?.id == moved.passage.id }
        assertTrue(checks.isNotEmpty() && checks.all { it.source?.id == F.REVISED_A }, "every citation resolves to the revised edition")
        assertTrue(checks.any { it.quote == QuoteMatch.EXACT }, "and the quotation beside it still matches: ${checks.map { it.quote }}")
        assertTrue(store.get(F.PAPER_A)!!.excerpts.any { it.id == "fx-a1" }, "the old passage stays on the original")
    }

    @Test fun aChangedQuotationIsLeftUnresolvedAndNothingChanges() = library { store, lib ->
        val original = lib[F.PAPER_A]
        val reworded = original.excerpts.first().copy(quote = "A sentence that the revised edition does not contain at all.")
        val result = reattach(reworded, original, lib[F.REVISED_A], store.list(), revisedLabel)
        assertIs<Reattachment.Unresolved>(result); assertTrue(result.reason.contains("not in"))
    }
}
