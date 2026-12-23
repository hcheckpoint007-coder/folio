package folio.research

import folio.*
import folio.research.Fixture.a1
import folio.research.Fixture.draft
import folio.research.Fixture.library
import folio.research.Fixture.paperA
import kotlin.test.*

class CitationTest {
    @Test fun citationKeepsTheLongstandingFormat() {
        // Byte-for-byte what 8.x wrote, so old drafts and new insertions look alike.
        assertEquals("[Brontë, Émile 2021, p. 47](folio://excerpt/a1)", citation(paperA, a1))
        val bare = paperA.copy(title = "A [bracketed]\ntitle", source = Source())
        assertEquals("[A (bracketed) title, p. 47](folio://excerpt/a1)", citation(bare, a1))
        assertEquals("[Source](folio://excerpt/a1)", citation(bare.copy(title = ""), a1.copy(label = "")))
        assertEquals("\n> ${a1.quote}\n\n${citation(paperA, a1)}\n", insertion(InsertForm.QUOTE, paperA, a1))
        assertEquals("Supports the main claim. ${citation(paperA, a1)}", insertion(InsertForm.OBSERVATION, paperA, a1))
        assertNull(insertion(InsertForm.OBSERVATION, paperA, Fixture.a2))
        assertNull(insertion(InsertForm.QUOTE, paperA, a1.copy(quote = " ")))
        // Every inserted form is found again by the link parser.
        for (form in InsertForm.entries) insertion(form, paperA, a1)?.let {
            assertEquals(listOf("a1"), folioLinks(it).map(FolioLink::id))
        }
    }

    @Test fun linksInsideCodeAreLiteral() {
        val links = folioLinks(draft.text)
        assertFalse(links.any { draft.text.substring(0, it.start).endsWith("val x = \"") })
        val code = codeRanges(draft.text)
        assertTrue(code.any { "not a citation" in draft.text.substring(it.first, it.last + 1) })
        assertTrue(code.any { draft.text.substring(it.first, it.last + 1) == "`[code](folio://excerpt/a1)`" })
        assertEquals(listOf("a1", "a1", "a2", "b1", "b1", "p1", "nowhere", "t1", "e1", "c1", "d1", "note-1", "ink-1", "a1"),
            links.map { it.id })
        // An unclosed fence runs to the end, as Markdown renders it.
        val open = "Intro [x](folio://doc/a)\n```\n[y](folio://doc/b)"
        assertEquals(listOf("a"), folioLinks(open).map { it.id })
        // Double backtick spans may contain single backticks.
        assertTrue(folioLinks("``a ` [x](folio://doc/a) ``").isEmpty())
    }

    @Test fun resolutionUsesStoredIdentityNeverTitles() {
        val lib = Library(library)
        fun anchor(id: String) = lib.resolve(FolioLink(0, 0, "", LinkKind.EXCERPT, id)).anchor
        assertEquals(Anchor.VALID, anchor("a1"))
        assertEquals(Anchor.MISSING, anchor("nowhere"))
        assertEquals(Anchor.IN_TRASH, anchor("t1"))
        assertEquals(Anchor.PDF_CHANGED, anchor("e1"))
        val lost = Library(listOf(paperA.copy(excerpts = listOf(a1.copy(page = 99)))))
        assertEquals(Anchor.LOCATION_LOST, lost.resolve(FolioLink(0, 0, "", LinkKind.EXCERPT, "a1")).anchor)
        // A different paper with the same title is not a replacement.
        val impostor = paperA.copy(id = "other", excerpts = emptyList())
        assertEquals(Anchor.MISSING, Library(listOf(impostor)).resolve(FolioLink(0, 0, "", LinkKind.EXCERPT, "a1")).anchor)
    }

    @Test fun pickerOffersEverySourceInProjectWithoutTheTenItemCap() {
        val all = citeCandidates(draft, library, CiteScope())
        val ink = all.items.filter { it.second.kind == CandidateKind.INK }
        // 30 words plus one grouped transcript: no first-ten limit and no duplicate per group.
        assertEquals(31, ink.size)
        assertEquals(1, ink.count { it.second.stroke?.group == "g1" })
        assertTrue(all.items.none { it.second.source.project != "Birds" })
        assertTrue(all.items.none { it.second.source.deleted })
        assertTrue(all.items.none { it.second.kind == CandidateKind.DOCUMENT && it.second.source.id == draft.id })
        // A private paper never appears in a shared draft; it is only counted.
        assertTrue(all.items.none { it.second.source.localOnly })
        assertEquals(2, all.hiddenPrivate)
        val privateDraft = citeCandidates(draft.copy(localOnly = true), library, CiteScope())
        assertTrue(privateDraft.items.any { it.second.excerpt?.id == "p1" })
        // Pinned sources lead, then recently used items in recency order.
        val recent = citeCandidates(draft, library, CiteScope(recent = listOf("b1", "w7")))
        assertEquals(listOf("b1", "w7"), recent.items.take(2).map { it.second.id })
        assertEquals(Shelf.PINNED, recent.items[2].first)
        // Pagination covers everything exactly once.
        val pages = (0 until all.pages(7)).flatMap { all.page(it, 7) }
        assertEquals(all.items, pages)
    }

    @Test fun searchAndScope() {
        fun ids(scope: CiteScope) = citeCandidates(draft, library, scope).items.map { it.second.id }
        assertEquals(listOf("b1"), ids(CiteScope("interval length")))
        assertEquals(listOf("a1"), ids(CiteScope("12% shortened")))
        // Search ignores accents and case.
        assertTrue("paper-e" in ids(CiteScope("EDITION")))
        assertTrue("x1" !in ids(CiteScope("bees")))
        assertTrue("x1" in ids(CiteScope("bees", allProjects = true)))
        assertTrue("x1" in ids(CiteScope("bees", chosen = setOf("paper-x"))))
        assertEquals(Shelf.CHOSEN, citeCandidates(draft, library, CiteScope("bees", chosen = setOf("paper-x"))).items.first().first)
        // Partial words match while typing.
        assertTrue("ink-1" in ids(CiteScope("starl coun")))
    }
}

class FitInsertionTest {
    private fun put(text: String, at: Int, value: String) = text.substring(0, at) + folio.research.fitInsertion(text.substring(0, at), text.substring(at), value) + text.substring(at)
    private val cite = "[Folio 2026, p. 1](folio://excerpt/a1)"

    @org.junit.Test fun aCitationAtTheStartOfAHeadingBecomesItsOwnParagraphAndTheHeadingStays() {
        val out = put("# The hidden denominator\n\nText.", 0, cite)
        kotlin.test.assertEquals("$cite\n\n# The hidden denominator\n\nText.", out)
        kotlin.test.assertTrue(out.lines().contains("# The hidden denominator"))
        for (line in listOf("> quoted", "- item", "1. first", "| a | b |", "[graph](folio://stroke/s1)"))
            kotlin.test.assertTrue(put(line, 0, cite).endsWith("\n\n$line"), line)
    }
    @org.junit.Test fun inlineTextGetsSpacesOnlyWhereItTouchesAWord() {
        kotlin.test.assertEquals("as shown $cite here", put("as shown here", 9, cite).let { it.replace("  ", " ") })
        kotlin.test.assertEquals("word $cite more", put("wordmore", 4, cite))
        kotlin.test.assertEquals("end. $cite", put("end.", 4, cite))
    }
    @org.junit.Test fun aQuotationAlwaysGetsItsOwnParagraph() {
        val quote = "\n> A line.\n\n$cite\n"
        kotlin.test.assertEquals("Intro.\n\n> A line.\n\n$cite\n\nMore.", put("Intro.More.", 6, quote))
        kotlin.test.assertEquals("> A line.\n\n$cite\n", put("", 0, quote))
        kotlin.test.assertEquals("Intro.\n\n> A line.\n\n$cite\n\nNext", put("Intro.\n\nNext", 8, quote))
    }

    @kotlin.test.Test fun loneMarksOfCodeFarApartHideNoLink() {
        val text = "A stray ` here.\n\nRecall was 72% [Lee](folio://excerpt/x1).\n\nAnother ` there."
        kotlin.test.assertEquals(listOf("x1"), folioLinks(text).map { it.id })
        kotlin.test.assertEquals(emptyList(), folioLinks("Code `[Lee](folio://excerpt/x1)` stays code.").map { it.id })
        kotlin.test.assertEquals(emptyList(), folioLinks("Code `over a line\n[Lee](folio://excerpt/x1)` too.").map { it.id })
    }
}
