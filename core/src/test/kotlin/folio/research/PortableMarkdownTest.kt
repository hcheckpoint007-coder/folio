package folio.research

import folio.*
import folio.research.Fixture.draft
import folio.research.Fixture.library
import java.io.File
import java.security.MessageDigest
import kotlin.test.*

class PortableMarkdownTest {
    private val export = portableMarkdown(draft, library)
    private val md = export.markdown

    @Test fun matchesTheReviewedFixture() {
        // The fixture is also checked by scripts/check-portable-markdown.py, a reader that knows nothing of Folio.
        val out = File("build/portable/starlings.md").apply { parentFile.mkdirs(); writeText(md) }
        val expected = javaClass.getResource("/portable/starlings.md")?.readText()
        assertNotNull(expected, "Missing fixture; review ${out.absolutePath} and copy it to src/test/resources/portable/")
        assertEquals(expected, md)
    }

    @Test fun numberedReferencesFromCitedSourcesOnly() {
        assertEquals(listOf("paper-a", "paper-b", "paper-e", "paper-c", "paper-d"), export.references.map { it.source.id })
        assertEquals((1..5).toList(), export.references.map { it.number })
        // Uncited papers in the library never appear.
        assertFalse("Bees and intervals" in md)
        // Repeated citations of one source share a number; each keeps its own page locator.
        assertEquals(4, Regex("""\[1, p\. 47]""").findAll(md).count())
        assertContains(md, "Brontë, Émile 2021 [1, p. 47]")
        assertContains(md, "the reply [2, p. iv]")
        assertContains(md, "Rate [2, p. iv]")
        // Nested punctuation survives around the citation.
        assertContains(md, "Nested (punctuation (with Brontë, Émile 2021 [1, p. 47])).")
    }

    @Test fun nothingInternalOrLocalLeaks() {
        assertFalse(Regex("""folio://""").findAll(md).any { m -> codeRanges(md).none { m.range.first in it } })
        for (id in listOf("paper-a", "a1x", "draft-1", "note-1", "ink-1")) assertFalse(md.contains("($id)") || md.contains("/$id"))
        assertFalse("file:" in md.replace("```kotlin", ""))
        assertFalse("/storage/" in md)
        // The private source is left out entirely, including its author named in the caption.
        assertFalse("Secret Person" in md)
        assertFalse("Confidential" in md)
        assertContains(md, PRIVATE_MARK)
        // Links to notes and handwriting become plain text.
        assertContains(md, "see the field notebook and counts.")
    }

    @Test fun codeIsByteIdentical() {
        val fence = "```kotlin\nval x = \"[not a citation](folio://excerpt/a1)\"\n```"
        assertContains(md, fence)
        assertContains(md, "Inline `[code](folio://excerpt/a1)` stays")
        assertTrue(export.issues.any { it.problem == Problem.CODE_LINK })
    }

    @Test fun missingReferencesAreMarkedAndListed() {
        assertFalse(export.complete)
        assertEquals(3, export.unresolved)
        assertContains(md, "Gone 2000, p. 1 $MISSING_MARK")
        assertContains(md, "Old Author 1999, p. 3 $MISSING_MARK")
        assertTrue(md.trimEnd().endsWith("*Incomplete: 3 citations have no reference and are marked in the text.*"))
        val problems = export.issues.map { it.problem }.toSet()
        assertTrue(setOf(Problem.MISSING, Problem.IN_TRASH, Problem.PRIVATE, Problem.PDF_CHANGED, Problem.INVALID_DOI,
            Problem.INVALID_URL, Problem.INCOMPLETE, Problem.LOCAL_LINK).all { it in problems })
    }

    @Test fun referencesUseOnlyKnownValidatedFields() {
        val entries = export.references.associate { it.source.id to it.entry }
        assertEquals("Brontë, Émile (2021). Interval timing in starlings. <https://doi.org/10.5555/starling.2021>", entries["paper-a"])
        // No author, no date, a broken DOI and a local file URL: only the escaped title remains.
        assertEquals("Rate \\& \\*timing\\*: a \\[critical\\] reply\\_.", entries["paper-b"])
        assertEquals("Ngũgĩ wa Thiong'o (2019-05-02). Revised édition. <https://example.org/revised?x=1&y=2>", entries["paper-e"])
        assertEquals("Source details missing.", referenceEntry(Doc(title = "Untitled")))
        assertEquals("Only a title (2020).", referenceEntry(Doc(title = "Only a title", source = Source(date = "2020"))))
        assertEquals("\\# Not a heading.", referenceEntry(Doc(title = "# Not a heading")))
        assertEquals("1999\\. A list?", referenceEntry(Doc(title = "1999. A list?")))
    }

    @Test fun validation() {
        assertEquals("10.1000/xyz(1)", doi("doi: 10.1000/xyz(1)"))
        assertEquals("10.1000/abc", doi("https://dx.doi.org/10.1000/abc"))
        assertNull(doi("10.1/short"))
        assertNull(doi("10.1000/has space"))
        assertNull(doi("not-a-doi"))
        assertEquals("https://example.org/a?b=1", webUrl("https://example.org/a?b=1"))
        for (bad in listOf("file:///x", "http://localhost:8080/x", "http://127.0.0.1/x", "https://user:pw@example.org/",
                "javascript:alert(1)", "https://printer.local/", "folio://doc/x", "https://exa mple.org", "http://intranet/x"))
            assertNull(webUrl(bad), bad)
    }

    @Test fun exportNeverChangesTheDraftOrTheRawExport() {
        val before = rawMarkdown(draft).copyOf()
        val sha = MessageDigest.getInstance("SHA-256").digest(before).joinToString("") { "%02x".format(it) }
        portableMarkdown(draft, library)
        bibtex(export.references.map { it.source })
        reviewSources(draft, library)
        assertContentEquals(before, rawMarkdown(draft))
        assertContentEquals(draft.text.toByteArray(), rawMarkdown(draft))
        assertEquals(sha, MessageDigest.getInstance("SHA-256").digest(rawMarkdown(draft)).joinToString("") { "%02x".format(it) })
        assertEquals(Fixture.draftText, draft.text)
    }

    @Test fun markerNeverBecomesALink() {
        val text = "See [x, p. 47](folio://excerpt/a1)(aside) and [y](folio://excerpt/nowhere)[z]."
        val out = portableMarkdown(Doc(text = text), library).markdown
        assertContains(out, "See x \\[1, p. 47](aside)")
        assertContains(out, "y \\[missing source][z].")
    }

    @Test fun draftWithoutLinksIsUnchangedApartFromTrailingSpace() {
        val plain = Doc(text = "# Title\n\nJust *prose* with a [web link](https://example.org).\n\n\n")
        val out = portableMarkdown(plain, emptyList())
        assertEquals("# Title\n\nJust *prose* with a [web link](https://example.org).\n", out.markdown)
        assertTrue(out.complete)
        assertTrue(out.references.isEmpty())
    }

    @Test fun bibtexKeysAreStableUniqueAndEscaped() {
        val sources = export.references.map { it.source } + Fixture.paperP
        val bib = bibtex(sources)
        assertEquals(bib.text, bibtex(sources).text)
        // paper-b has no author or date and no usable link: not adequate, so it is skipped, not invented.
        assertEquals(listOf("paper-b"), bib.skipped.map { it.id })
        assertEquals("bronte2021interval", bib.keys["paper-a"])
        assertEquals("smith2020", bib.keys["paper-c"])
        assertEquals("smith2020a", bib.keys["paper-d"])
        assertEquals("thiongo2019revised", bib.keys["paper-e"])
        assertEquals(bib.keys.values.size, bib.keys.values.map { it.lowercase() }.toSet().size)
        assertContains(bib.text, "@misc{bronte2021interval,\n  title = {Interval timing in starlings},\n  author = {Brontë, Émile},\n  year = {2021},\n  doi = {10.5555/starling.2021}\n}")
        assertContains(bib.text, "  year = {2019},\n  date = {2019-05-02},\n  url = {https://example.org/revised?x=1&y=2}")
        val tricky = Doc(id = "t", title = "50% of {braces} & \\back_slash #1 ~ ^", source = Source(author = "Ann", date = "circa 1900"))
        val one = bibtex(listOf(tricky)).text
        assertContains(one, "title = {50\\% of \\{braces\\} \\& \\textbackslash{}back\\_slash \\#1 \\textasciitilde{} \\textasciicircum{}}")
        assertContains(one, "note = {circa 1900}")
        assertFalse("year" in one)
        // No guessed publication type.
        assertTrue(Regex("""(?m)^@(\w+)\{""").findAll(bib.text).all { it.groupValues[1] == "misc" })
    }

    @Test fun everyFormOfLocalLinkIsRemoved() {
        val text = listOf(
            "Spaces [notes](</Users/someone/My Files/a.pdf>) here.",
            "Home [h](~/Documents/b.pdf), relative [r](../c.pdf), [d](./d.pdf).",
            "Windows [w](C:/Users/x/e.pdf) and [u](\\\\server\\share\\f.pdf).",
            "Auto <file:///Users/someone/g.pdf> link.",
            "<a href=\"/Users/someone/h.pdf\">h</a> <img src='file:///tmp/i.png'>",
            "",
            "[ref]: file:///Users/someone/j.pdf",
            "[ref2]: /Users/someone/k.pdf \"Title\"",
            "",
            "Kept: [site](https://example.org/a) and `[code](/Users/someone/l.pdf)`."
        ).joinToString("\n")
        val out = portableMarkdown(Doc(id = "d", title = "Draft", kind = Kind.DRAFT, text = text), emptyList()).markdown
        for (leak in listOf("/Users/someone/My", "~/Documents", "../c.pdf", "./d.pdf", "C:/Users", "server", "g.pdf", "h.pdf", "i.png", "j.pdf", "k.pdf"))
            assertFalse(leak in out, "$leak leaked:\n$out")
        assertContains(out, "[site](https://example.org/a)")
        assertContains(out, "`[code](/Users/someone/l.pdf)`")
    }

    @Test fun privateHandwritingAndPrivateNotesAreNotNamedEither() {
        val secret = Stroke(id = "s-1", transcript = "the confidential finding")
        val note = Doc(id = "n-1", title = "Private diary", strokes = listOf(secret), localOnly = true)
        val text = "From ${inkLink(secret)} and ${docLink(note)}."
        val export = portableMarkdown(Doc(id = "d", title = "Draft", kind = Kind.DRAFT, text = text), listOf(note))
        assertFalse("confidential" in export.markdown, export.markdown)
        assertFalse("Private diary" in export.markdown, export.markdown)
        assertEquals(2, export.markdown.split(PRIVATE_MARK).size - 1)
    }

    @Test fun privateNetworkAndTokenAddressesAreNotPrinted() {
        for (bad in listOf("http://10.0.0.4/paper", "https://192.168.1.20/x", "http://172.20.1.1/", "https://wiki.internal/p",
                "https://example.org/a.pdf?token=abc", "https://bucket.example.com/f?X-Amz-Signature=1", "http://[fd00::1]/x"))
            assertEquals(null, webUrl(bad), bad)
        for (good in listOf("https://www.fdic.gov/report", "https://example.org/a.pdf?page=2", "https://doi.org/10.1000/xyz"))
            assertEquals(good, webUrl(good), good)
    }
}
