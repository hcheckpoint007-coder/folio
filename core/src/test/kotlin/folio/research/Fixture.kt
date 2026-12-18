package folio.research

import folio.*

/** Synthetic library: original text, invented authors, no user data. */
internal object Fixture {
    private val box = listOf(Rect(.1f, .2f, .8f, .26f))
    val a1 = Excerpt(id = "a1", sourceId = "paper-a", hash = "a".repeat(64), page = 3, label = "47", rects = box,
        quote = "Rate rose by 12% when intervals shortened.", role = "Support",
        claim = "Short intervals raise rates", comment = "Supports the main claim.")
    val a2 = a1.copy(id = "a2", rects = listOf(Rect(.1f, .4f, .8f, .46f)), quote = "Longer gaps had no reliable effect.",
        comment = "", claim = "")
    val paperA = Doc(id = "paper-a", title = "Interval timing in starlings", kind = Kind.PDF, project = "Birds",
        pdfHash = "a".repeat(64), pages = 10, pinned = true,
        source = Source(author = "Brontë, Émile", date = "2021", doi = "https://doi.org/10.5555/starling.2021"),
        excerpts = listOf(a1, a2))
    val b1 = Excerpt(id = "b1", sourceId = "paper-b", hash = "b".repeat(64), page = 0, label = "iv", rects = box,
        quote = "No effect of interval length was found.", role = "Conflict", claim = "short intervals raise rates ")
    val paperB = Doc(id = "paper-b", title = "Rate & *timing*: a [critical] reply_", kind = Kind.PDF, project = "Birds",
        pdfHash = "b".repeat(64), pages = 2,
        source = Source(doi = "not-a-doi", url = "file:///storage/emulated/0/Download/reply.pdf"), excerpts = listOf(b1))
    val p1 = Excerpt(id = "p1", sourceId = "paper-p", hash = "c".repeat(64), page = 1, label = "2", rects = box,
        quote = "Unpublished counts.", claim = "Short intervals raise rates", role = "Conflict")
    val paperP = Doc(id = "paper-p", title = "Confidential lab notes", kind = Kind.PDF, project = "Birds", localOnly = true,
        pdfHash = "c".repeat(64), pages = 3, source = Source(author = "Secret Person", date = "2024"), excerpts = listOf(p1))
    val t1 = Excerpt(id = "t1", sourceId = "paper-t", hash = "d".repeat(64), page = 0, label = "3", rects = box, quote = "Old.")
    val paperT = Doc(id = "paper-t", title = "Withdrawn preprint", kind = Kind.PDF, project = "Birds", deleted = true,
        pdfHash = "d".repeat(64), pages = 1, source = Source(author = "Old Author", date = "1999"), excerpts = listOf(t1))
    val e1 = Excerpt(id = "e1", sourceId = "paper-e", hash = "0".repeat(64), page = 0, label = "9", rects = box, quote = "Revised.")
    val paperE = Doc(id = "paper-e", title = "Revised édition", kind = Kind.PDF, project = "Birds",
        pdfHash = "e".repeat(64), pages = 1, source = Source(author = "Ngũgĩ wa Thiong'o", date = "2019-05-02",
            url = "https://example.org/revised?x=1&y=2"), excerpts = listOf(e1))
    val c1 = Excerpt(id = "c1", sourceId = "paper-c", hash = "1".repeat(64), page = 0, label = "1", rects = box, quote = "C.")
    val paperC = Doc(id = "paper-c", title = "Same key one", kind = Kind.PDF, project = "Birds", pdfHash = "1".repeat(64),
        pages = 1, source = Source(author = "Smith", date = "2020", citeKey = "smith2020"), excerpts = listOf(c1))
    val d1 = c1.copy(id = "d1", sourceId = "paper-d", hash = "2".repeat(64))
    val paperD = Doc(id = "paper-d", title = "Same key two", kind = Kind.PDF, project = "Birds", pdfHash = "2".repeat(64),
        pages = 1, source = Source(author = "Smith", date = "2020", citeKey = "smith2020"), excerpts = listOf(d1))
    val ink = Stroke(id = "ink-1", transcript = "starling counts by hour", group = "g1")
    val inkTwin = Stroke(id = "ink-2", transcript = "starling counts by hour", group = "g1")
    val note = Doc(id = "note-1", title = "Field notebook", project = "Birds", strokes = listOf(ink, inkTwin) +
        (1..30).map { Stroke(id = "w$it", transcript = "word $it") })
    val elsewhere = Doc(id = "paper-x", title = "Bees and intervals", kind = Kind.PDF, project = "Bees",
        pdfHash = "f".repeat(64), pages = 4, source = Source(author = "Apis", date = "2018"),
        excerpts = listOf(Excerpt(id = "x1", sourceId = "paper-x", hash = "f".repeat(64), page = 1, label = "12", rects = box,
            quote = "Bees also sped up.")))

    val draftText = """
        |# Starlings · draft
        |
        |Short intervals raise response rates [Brontë, Émile 2021, p. 47](folio://excerpt/a1). The effect is "Rate rose by 12% when intervals shortened." [Brontë, Émile 2021, p. 47](folio://excerpt/a1)
        |
        |A second passage on the same page [Brontë, Émile 2021, p. 47](folio://excerpt/a2), and a reply (see [the reply, p. iv](folio://excerpt/b1)).
        |
        |> No effect of interval length was found at all.
        |
        |[Rate, p. iv](folio://excerpt/b1)
        |
        |Private evidence [Secret Person 2024, p. 2](folio://excerpt/p1). Missing [Gone 2000, p. 1](folio://excerpt/nowhere). Trashed [Old Author 1999, p. 3](folio://excerpt/t1). Changed [Ngũgĩ wa Thiong'o 2019-05-02, p. 9](folio://excerpt/e1). Keys [Smith 2020, p. 1](folio://excerpt/c1) and [Smith 2020, p. 1](folio://excerpt/d1).
        |
        |```kotlin
        |val x = "[not a citation](folio://excerpt/a1)"
        |```
        |
        |Inline `[code](folio://excerpt/a1)` stays; see the [field notebook](folio://doc/note-1) and [counts](folio://stroke/ink-1).
        |
        |Nested (punctuation (with [Brontë, Émile 2021, p. 47](folio://excerpt/a1))). A local copy is [here](file:///storage/emulated/0/a.pdf).
        |
        |Most birds always respond faster when intervals are short.
        |""".trimMargin()

    val draft = Doc(id = "draft-1", title = "Starlings", kind = Kind.DRAFT, project = "Birds", text = draftText)
    val library = listOf(paperA, paperB, paperP, paperT, paperE, paperC, paperD, note, elsewhere, draft)
}
