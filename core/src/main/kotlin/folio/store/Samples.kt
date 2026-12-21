package folio

import folio.Study.FOOT
import folio.Study.Line
import folio.Study.Sheet
import folio.compute.confirmLine
import java.io.InputStream

/** Two more invented cases for trying Folio on: counts that cannot show who changed, and a reason nobody recorded. */
internal object School {
    const val PROJECT = "School record"
    const val TOTALS = "school-totals"; const val MATCHED = "school-matched"; const val NOTES = "school-notes"
    const val CITED = "school-cited"
    private val totals = listOf(Sheet(Study.opening("Two tests, one year", "Totals for the whole year group", "SAMPLE C     2026") + listOf(
        Line(60, 188, 13, "The same 100 students took two tests with the same pass mark."),
        Line(60, 207, 13, "50 passed the first test and 60 passed the second test. All of them"),
        Line(60, 226, 13, "took both."),
        Line(60, 262, 13, "The office keeps the two lists of results separately."), Line(60, 716, 9, FOOT, 2))))
    private val matched = listOf(Sheet(Study.opening("The two lists, side by side", "Each student's first and second result", "SAMPLE D     2026") + listOf(
        Line(60, 188, 13, "30 of the same 100 students passed both tests."),
        Line(60, 207, 13, "The office put the two lists together in May."), Line(60, 716, 9, FOOT, 2))))

    fun documents(store: (InputStream) -> String): List<Doc> {
        val hash = store(Study.pdf(totals).inputStream()); val ink = "school-claim"
        return listOf(
            Doc(id = NOTES, title = "Who started passing?", project = PROJECT, notebook = "Notes", tags = listOf("sample"), pinned = true,
                strokes = Hand.write("who started passing?", 74f, 112f, 2.1f, "school-title", transcript = "Who started passing?") +
                    Hand.write("50 passed in autumn, 60 in spring", 76f, 182f, 1.4f, "school-line", 60, transcript = "50 passed in autumn, 60 in spring") +
                    Hand.write("exactly ten students started passing", 76f, 262f, 1.5f, ink, 140)),
            Doc(id = "school-draft", title = "Letter to parents", project = PROJECT, notebook = "Writing", kind = Kind.DRAFT, tags = listOf("sample"),
                text = "# Letter to parents\n\nThis year the same students sat two tests.\n\nExactly ten students started passing. [Sample C 2026, p. 1](folio://excerpt/$CITED)\n\nWe will write again in autumn.\n"),
            Doc(id = TOTALS, title = "Two tests, one year", project = PROJECT, notebook = "Reading", kind = Kind.PDF, pdfHash = hash, pages = 1, pageText = totals.map { it.text }, tags = listOf("sample"),
                source = Source(author = "Sample C", date = "2026", citeKey = "SampleC2026"),
                excerpts = listOf(Excerpt(id = CITED, sourceId = TOTALS, hash = hash, page = 0, label = "1", role = "Support",
                    quote = "The same 100 students took two tests with the same pass mark. 50 passed the first test and 60 passed the second test.",
                    rects = listOf(Rect(60f / 576, 177f / 768, 420f / 576, 192f / 768), Rect(60f / 576, 196f / 768, 424f / 576, 211f / 768)))))
        )
    }
    /** The record that settles it. Added only when asked for. */
    fun matched(store: (InputStream) -> String): Doc = Doc(id = MATCHED, title = "The two lists, side by side", project = PROJECT, notebook = "Reading", kind = Kind.PDF,
        pdfHash = store(Study.pdf(matched).inputStream()), pages = 1, pageText = matched.map { it.text }, tags = listOf("sample"), source = Source(author = "Sample D", date = "2026", citeKey = "SampleD2026"))
}

/** An argument without numbers: two passages, and a draft that says more than either of them. */
internal object Report {
    const val PROJECT = "A postponed report"
    private fun page(title: String, about: String, tag: String, vararg lines: String) = listOf(Sheet(Study.opening(title, about, tag) + lines.mapIndexed { i, l -> Line(60, 188 + i * 19, 13, l) } + Line(60, 716, 9, FOOT, 2)))
    fun documents(store: (InputStream) -> String): List<Doc> {
        val journal = page("The change at the works", "From a trade journal", "SAMPLE E     2026", "Two interviewed engineers described the change as a way to save time.")
        val minutes = page("Minutes, 4 March", "From the board's own record", "SAMPLE F     2026", "The board postponed publication until the review ended.")
        fun paper(id: String, title: String, author: String, sheets: List<Sheet>, quote: String, cited: String) = store(Study.pdf(sheets).inputStream()).let { hash ->
            Doc(id = id, title = title, project = PROJECT, notebook = "Reading", kind = Kind.PDF, pdfHash = hash, pages = 1, pageText = sheets.map { it.text }, tags = listOf("sample"), source = Source(author = author, date = "2026"),
                excerpts = listOf(Excerpt(id = cited, sourceId = id, hash = hash, page = 0, label = "1", quote = quote, rects = listOf(Rect(60f / 576, 177f / 768, 480f / 576, 192f / 768))))) }
        return listOf(
            Doc(id = "report-draft", title = "Why the report was late", project = PROJECT, notebook = "Writing", kind = Kind.DRAFT, tags = listOf("sample"),
                text = "# Why the report was late\n\nThe board deliberately suppressed the findings to save time [Sample E 2026, p. 1](folio://excerpt/report-e), and publication was delayed [Sample F 2026, p. 1](folio://excerpt/report-f).\n"),
            paper("report-journal", "The change at the works", "Sample E", journal, "Two interviewed engineers described the change as a way to save time.", "report-e"),
            paper("report-minutes", "Minutes, 4 March", "Sample F", minutes, "The board postponed publication until the review ended.", "report-f"))
    }
}

/** A page of handwriting that works itself out: three confirmed lines, one of them from a paper, and one left to confirm. */
internal object Season {
    const val PROJECT = "A season of seed"
    fun documents(store: (InputStream) -> String): List<Doc> {
        val quote = "Each feeder was emptied of 0.25 kg of seed a day."
        val sheets = listOf(Sheet(Study.opening("What the feeders used", "From a garden record", "SAMPLE G     2026") + Line(60, 188, 13, quote) + Line(60, 207, 13, "The count ran through the winter and was not repeated.") + Line(60, 716, 9, FOOT, 2)))
        val hash = store(Study.pdf(sheets).inputStream())
        var n = 0L; fun line(id: String, words: String, hand: String, y: Float, link: String? = null) = Hand.write(hand, 90f, y, 1.7f, id, order = n, transcript = words, group = id, seed = id.hashCode()).map { it.copy(link = link) }.also { n += it.size }
        val ink = line("season-need", "need = daily × days", "need = daily x days", 190f) + line("season-daily", "daily = 0.25 kg", "daily = 0.25 kg", 270f, "folio://excerpt/season-g") + line("season-days", "days = 90", "days = 90", 350f) +
            line("season-bag", "bag = 25 kg", "bag = 25 kg", 470f) + line("season-left", "left = bag - need", "left = bag - need", 550f)
        val page = Doc(id = "season-notes", title = "Seed for the winter", project = PROJECT, notebook = "Notes", tags = listOf("sample"), pinned = true, strokes = ink)
        fun Doc.sure(id: String, words: String) = confirmLine(ink.filter { it.group == id }.mapTo(hashSetOf()) { it.id }, words, "2026-12-19")
        return listOf(page.sure("season-need", "need = daily × days").sure("season-daily", "daily = 0.25 kg").sure("season-days", "days = 90"),
            Doc(id = "season-record", title = "What the feeders used", project = PROJECT, notebook = "Reading", kind = Kind.PDF, pdfHash = hash, pages = 1, pageText = sheets.map { it.text }, tags = listOf("sample"), source = Source(author = "Sample G", date = "2026"),
                excerpts = listOf(Excerpt(id = "season-g", sourceId = "season-record", hash = hash, page = 0, label = "1", quote = quote, rects = listOf(Rect(60f / 576, 177f / 768, 400f / 576, 192f / 768))))))
    }
}
