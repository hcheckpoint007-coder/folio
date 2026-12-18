package folio.research

import folio.*
import kotlin.test.*

/** A large synthetic library: the picker, review and export stay interactive on the JVM. */
class ResearchScaleTest {
    @Test fun largeLibraryAndLongDraft() {
        val box = listOf(Rect(.1f, .1f, .5f, .15f))
        val papers = (0 until 1500).map { p ->
            val hash = "%064x".format(p)
            Doc(id = "paper-$p", title = "Paper $p on intervals", kind = Kind.PDF, project = if (p % 3 == 0) "Other" else "Birds",
                pdfHash = hash, pages = 30, source = Source(author = "Author $p", date = "${1990 + p % 30}"),
                excerpts = (0 until 20).map { e ->
                    Excerpt(id = "e-$p-$e", sourceId = "paper-$p", hash = hash, page = e, label = "${e + 1}", rects = box,
                        quote = "Passage $e of paper $p about starling visits.", claim = "Claim ${e % 7}",
                        role = if (e % 4 == 0) "Conflict" else "Support")
                })
        }
        val notes = (0 until 300).map { n -> Doc(id = "note-$n", title = "Note $n", project = "Birds",
            strokes = (0 until 40).map { Stroke(id = "s-$n-$it", transcript = "word $it in note $n") }) }
        val text = (0 until 600).joinToString("\n\n") { i ->
            val p = (i * 7) % 1500
            "Sentence $i shows a 12% rise [Author $p, p. 3](folio://excerpt/e-$p-2)."
        }
        val draft = Doc(id = "draft", kind = Kind.DRAFT, project = "Birds", text = text)
        val library = papers + notes + draft
        fun <T> timed(name: String, block: () -> T): T {
            block() // warm up
            val start = System.nanoTime()
            val value = block()
            val ms = (System.nanoTime() - start) / 1_000_000
            println("$name: $ms ms")
            assertTrue(ms < 5000, "$name took $ms ms")
            return value
        }
        val all = timed("picker, empty query, 20,000 passages + 12,000 words in scope") { citeCandidates(draft, library, CiteScope()) }
        assertTrue(all.items.size > 20_000)
        val index = CiteIndex(draft, library)
        timed("picker index, first two-word query") { CiteIndex(draft, library).search(CiteScope("starling paper")) }
        index.search(CiteScope("s"))
        timed("picker index, next query while typing") { index.search(CiteScope("starling paper 12")) }
        val review = timed("source review, 600 citations") { reviewSources(draft, library) }
        assertEquals(600, review.checks.size)
        val export = timed("portable markdown, 600 citations") { portableMarkdown(draft, library) }
        assertTrue(export.complete)
        timed("bibtex") { bibtex(export.references.map { it.source }) }
    }
}
