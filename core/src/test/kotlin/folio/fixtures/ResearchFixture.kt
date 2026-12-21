package folio.fixtures

import folio.*
import java.security.MessageDigest

/**
 * One deterministic research library for tests, built into any Store. Everything in it is original and
 * synthetic: invented authors, invented findings, generated papers. Fixed IDs and fixed bytes make every
 * build identical, so tests can name documents, excerpts and sheets directly.
 *
 * It deliberately contains the awkward cases, which is why it is a test fixture and not the public sample:
 *
 * - two papers that reach conflicting conclusions, each with a captured passage;
 * - a revised edition of the first paper, with a front page and journal page numbers (101, 102, ...),
 *   so the same passage has a different physical page and a different printed label;
 * - a scanned page: rotated 90 degrees, pixels only, no text layer;
 * - a paper whose file has gone missing from the library after it was saved;
 * - a handwritten graph with a reviewed caption;
 * - a draft in English and Telugu that cites both papers, including one quotation that does not match
 *   the passage it cites;
 * - a project kept on this device, whose note carries [MARKER] so a test can prove it never leaves;
 * - a note with two blank sheets that look identical, with an [oracle][BlankSheets] that tells them apart.
 *
 * The 200-page notebook for performance work is separate: [largeNotebook].
 */
internal object ResearchFixture {
    const val GARDEN = "Garden study"
    const val PRIVATE = "Private · Lab notes"
    /** Appears only in the private project. Finding it anywhere else is a leak. */
    const val MARKER = "PRIVATE-MARKER-QZ7H4K"

    const val PAPER_A = "fx-paper-a"
    const val PAPER_B = "fx-paper-b"
    const val REVISED_A = "fx-paper-a-revised"
    const val SCAN = "fx-scan"
    const val MISSING = "fx-missing"
    const val GRAPH = "fx-graph"
    const val DRAFT = "fx-draft"
    const val BLANKS = "fx-blanks"
    const val PRIVATE_NOTE = "fx-private"
    const val LARGE = "fx-large"

    const val DOI_A = "10.5555/folio.fixture.wren"
    const val CLAIM = "Feeders have a morning peak"

    /** What [build] put in the store, as the store holds it. */
    class Library(val docs: Map<String, Doc>, val blobs: Map<String, String>, val sheets: BlankSheets, val lost: Boolean) {
        /** Papers whose file is in the store, as built. */
        val present: Map<String, String> get() = if (lost) blobs - MISSING else blobs
        operator fun get(id: String): Doc = docs.getValue(id)
    }

    /**
     * Test-only identity for the two blank sheets of [BLANKS]. Their content is the same, so nothing a person
     * sees tells them apart; their page IDs do. [where] answers "at which position is original sheet A now".
     */
    class BlankSheets(val doc: String, val a: String, val b: String) {
        fun where(store: Store, sheet: String): Int = store.pageIds(store.get(doc)!!).indexOf(sheet)
    }

    // ---- The papers ---------------------------------------------------------------------------------

    private fun title(text: String) = TestPdf.Line(110, text, size = 24)
    private fun byline(text: String) = TestPdf.Line(140, text, size = 11, serif = false)
    private fun footer(text: String) = TestPdf.Line(740, text, size = 9, serif = false)

    val A_FINDING = TestPdf.Line(170, "Visits doubled in the hour after sunrise.", size = 14)
    val A_CONCLUSION = TestPdf.Line(250, "Feeding at this site depends on the time of day.", size = 14)
    val B_FINDING = TestPdf.Line(256, "No hour of the morning differed from the others.", size = 14)

    private val paperA = listOf(
        TestPdf.Page(listOf(
            title("Morning visits at a garden feeder"),
            byline("Ada Wren   /   Field notes on small birds   /   2024"),
            TestPdf.Line(190, "We counted landings at one feeder for twenty mornings."),
            TestPdf.Line(212, "Each count ran from sunrise for three hours."),
            footer("Illustrative data. Not a real study."))),
        TestPdf.Page(listOf(
            TestPdf.Line(110, "Results", size = 20),
            A_FINDING,
            TestPdf.Line(200, "After nine the rate fell back to the night average."),
            A_CONCLUSION,
            footer("Illustrative data. Not a real study."))),
        TestPdf.Page(listOf(
            TestPdf.Line(110, "Limitations", size = 20),
            TestPdf.Line(160, "One feeder, one garden, one month."),
            footer("Illustrative data. Not a real study.")))
    )

    private val paperB = listOf(
        TestPdf.Page(listOf(
            title("No morning peak at city feeders"),
            byline("Mira Finch   /   Urban Birds Review   /   2025"),
            TestPdf.Line(190, "Six feeders were watched for a whole season."),
            TestPdf.Line(212, "Landings were counted in each hour from sunrise to noon."),
            B_FINDING,
            footer("Illustrative data. Not a real study."))),
        TestPdf.Page(listOf(
            TestPdf.Line(110, "Discussion", size = 20),
            TestPdf.Line(160, "Earlier single-site reports of a morning peak may reflect one garden."),
            footer("Illustrative data. Not a real study.")))
    )

    /** The first paper again, after a journal took it: a front page, then pages numbered from 101. */
    private val revisedA = listOf(TestPdf.Page(listOf(
        title("Morning visits at a garden feeder"),
        byline("Ada Wren   /   Revised edition   /   2025"),
        TestPdf.Line(190, "This edition follows the journal's page numbers."),
        footer("Illustrative data. Not a real study.")))) + paperA
    private val revisedLabels = listOf(TestPdf.Labels(0, "r"), TestPdf.Labels(1, "D", 101))

    /** A paper form photographed on its side: five rows of dark marks on light paper, no text layer. */
    private fun scan(): TestPdf.Page {
        val w = 96; val h = 128
        val grey = ByteArray(w * h) { 0xf2.toByte() }
        for (row in 0 until 5) for (y in 20 + row * 20 until 26 + row * 20) for (x in 10 until 86) {
            // Irregular marks, like handwriting seen from afar.
            if ((x * 7 + y * 3 + row * 11) % 9 < 6) grey[y * w + x] = 0x38
        }
        for (x in 6 until 90) { grey[8 * w + x] = 0x20; grey[118 * w + x] = 0x20 }
        return TestPdf.Page(rotate = 90, raster = TestPdf.Raster(w, h, grey))
    }

    private val borrowed = listOf("Chapter 4", "Chapter 4, continued", "Notes").map { heading ->
        TestPdf.Page(listOf(TestPdf.Line(110, heading, size = 20), footer("Illustrative data. Not a real study.")))
    }

    fun paperBytes(id: String): ByteArray = when (id) {
        PAPER_A -> TestPdf.bytes(paperA)
        PAPER_B -> TestPdf.bytes(paperB)
        REVISED_A -> TestPdf.bytes(revisedA, revisedLabels)
        SCAN -> TestPdf.bytes(listOf(scan()))
        MISSING -> TestPdf.bytes(borrowed)
        else -> error("No paper $id")
    }

    private fun text(pages: List<TestPdf.Page>) = pages.map { page -> page.lines.joinToString("\n") { it.text } }

    /** The content hash of the paper whose file goes missing. */
    val missingHash: String by lazy {
        MessageDigest.getInstance("SHA-256").digest(paperBytes(MISSING)).joinToString("") { "%02x".format(it) }
    }

    // ---- Handwriting ---------------------------------------------------------------------------------

    private const val GRAPHITE = 0xff303e3c.toInt()
    private const val SEA = 0xff17675c.toInt()

    private fun stroke(id: String, points: List<Pair<Float, Float>>, order: Long, page: Int = 0, tool: Tool = Tool.PEN,
                       color: Int = GRAPHITE, width: Float = 2.6f, group: String? = null, transcript: String = "") =
        Stroke(id = id, page = page, tool = tool, color = color, width = width, order = order, group = group,
            transcript = transcript, samples = points.mapIndexed { i, (x, y) ->
                val t = i.toFloat() / maxOf(1, points.lastIndex)
                Sample(x, y, i * 8L, pressure = 0.3f + 0.6f * t * (1 - t) * 4 / 2, tilt = 0.5f, orientation = 1.1f)
            })

    private fun line(x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 12) =
        (0..steps).map { x0 + (x1 - x0) * it / steps to y0 + (y1 - y0) * it / steps }

    /** A short run of joined loops, the way a written word looks at a distance. */
    private fun word(x: Float, y: Float, letters: Int) = (0..letters * 8).map { i ->
        val t = i / 8f
        x + t * 13f + 3f * kotlin.math.sin(t * 6.283f) to y - 9f * kotlin.math.abs(kotlin.math.sin(t * 3.1416f))
    }

    /** Visits by hour: two axes, ticks, a curve that peaks after sunrise, and a reviewed caption. */
    private fun graph(): List<Stroke> = buildList {
        add(stroke("fx-axis-y", line(120f, 160f, 120f, 560f), 1))
        add(stroke("fx-axis-x", line(120f, 560f, 640f, 560f), 2))
        for (i in 1..6) add(stroke("fx-tick-$i", line(120f + i * 80, 552f, 120f + i * 80, 568f, 2), 2L + i))
        val visits = listOf(520f, 300f, 250f, 380f, 470f, 500f, 510f)
        val curve = visits.flatMapIndexed { i, y ->
            if (i == 0) listOf(120f to y) else line(120f + (i - 1) * 80, visits[i - 1], 120f + i * 80, y, 6).drop(1)
        }
        add(stroke("fx-curve", curve, 9, tool = Tool.FOUNTAIN, color = SEA, width = 3.2f))
        add(stroke("fx-caption-1", word(180f, 640f, 6), 10, group = "fx-caption", transcript = "visits by hour"))
        add(stroke("fx-caption-2", word(290f, 640f, 2), 11, group = "fx-caption"))
        add(stroke("fx-caption-3", word(330f, 640f, 4), 12, group = "fx-caption"))
    }

    // ---- The library ---------------------------------------------------------------------------------

    /**
     * Builds the library into [store]. With [loseFile] the borrowed chapter's file is deleted after saving;
     * without it every attachment is present, for tests that need a library Folio can export whole.
     */
    fun build(store: Store, loseFile: Boolean = true): Library {
        val blobs = listOf(PAPER_A, PAPER_B, REVISED_A, SCAN, MISSING).associateWith { store.putBlob(paperBytes(it).inputStream()) }
        check(blobs.getValue(MISSING) == missingHash)
        val a1 = Excerpt(id = "fx-a1", sourceId = PAPER_A, hash = blobs.getValue(PAPER_A), page = 1, label = "2",
            rects = listOf(TestPdf.rect(A_FINDING)), quote = A_FINDING.text, context = "Results",
            role = "Support", claim = CLAIM, comment = "One feeder only.")
        val a2 = Excerpt(id = "fx-a2", sourceId = PAPER_A, hash = blobs.getValue(PAPER_A), page = 1, label = "2",
            rects = listOf(TestPdf.rect(A_CONCLUSION)), quote = A_CONCLUSION.text, role = "Support", claim = CLAIM)
        val b1 = Excerpt(id = "fx-b1", sourceId = PAPER_B, hash = blobs.getValue(PAPER_B), page = 0, label = "1",
            rects = listOf(TestPdf.rect(B_FINDING)), quote = B_FINDING.text, role = "Conflict", claim = CLAIM,
            comment = "Six feeders, a whole season.")
        val docs = listOf(
            Doc(id = PAPER_A, title = "Morning visits at a garden feeder", kind = Kind.PDF, project = GARDEN,
                notebook = "Reading", pdfHash = blobs.getValue(PAPER_A), pages = paperA.size, pageText = text(paperA),
                source = Source(author = "Wren, Ada", date = "2024", doi = DOI_A, citeKey = "wren2024"),
                excerpts = listOf(a1, a2)),
            Doc(id = PAPER_B, title = "No morning peak at city feeders", kind = Kind.PDF, project = GARDEN,
                notebook = "Reading", pdfHash = blobs.getValue(PAPER_B), pages = paperB.size, pageText = text(paperB),
                source = Source(author = "Finch, Mira", date = "2025", doi = "10.5555/folio.fixture.finch",
                    citeKey = "finch2025"), excerpts = listOf(b1)),
            Doc(id = REVISED_A, title = "Morning visits at a garden feeder (revised edition)", kind = Kind.PDF,
                project = GARDEN, notebook = "Reading", pdfHash = blobs.getValue(REVISED_A), pages = revisedA.size,
                pageText = text(revisedA), source = Source(author = "Wren, Ada", date = "2025", doi = DOI_A)),
            Doc(id = SCAN, title = "Field sheet, photographed", kind = Kind.PDF, project = GARDEN, notebook = "Reading",
                pdfHash = blobs.getValue(SCAN), pages = 1, pageText = listOf("")),
            Doc(id = MISSING, title = "Borrowed chapter", kind = Kind.PDF, project = GARDEN, notebook = "Reading",
                pdfHash = missingHash, pages = borrowed.size, pageText = text(borrowed),
                source = Source(author = "Heron, Lu", date = "2019")),
            Doc(id = GRAPH, title = "Visits by hour", project = GARDEN, notebook = "Field notes",
                tags = listOf("graph"), strokes = graph(),
                text = "Counts from the first paper, drawn by hand. [The finding](folio://excerpt/fx-a1)"),
            Doc(id = DRAFT, title = "Is there a morning peak?", kind = Kind.DRAFT, project = GARDEN, notebook = "Writing",
                text = """# Is there a morning peak?

Two studies disagree. ఉదయం పక్షుల సందర్శనలు పెరుగుతాయా?

> ${A_FINDING.text}

[Wren 2024, p. 2](folio://excerpt/fx-a1)

> ${B_FINDING.text}

[Finch 2025, p. 1](folio://excerpt/fx-b1)

## A claim to check

> Visits tripled in the hour after sunrise.

[Wren 2024, p. 2](folio://excerpt/fx-a1)

The quotation above does not match the passage it cites.

గమనిక: పక్షుల లెక్క ఆరు. [See the graph](folio://doc/fx-graph)
"""),
            Doc(id = BLANKS, title = "Two blank sheets", project = GARDEN, notebook = "Field notes", pages = 2),
            Doc(id = PRIVATE_NOTE, title = "Unpublished counts", project = PRIVATE, notebook = "Lab",
                text = "Counts from the lab feeder, not for sharing. $MARKER",
                strokes = listOf(stroke("fx-private-ink", word(120f, 200f, 5), 1, transcript = MARKER)))
        )
        docs.forEach { store.save(it) }
        store.protectProject(PRIVATE)
        // The file is lost after saving, as when a library is copied without its attachments folder.
        if (loseFile) check(store.blob(missingHash).delete())
        val saved = docs.associate { it.id to store.get(it.id)!! }
        val ids = store.pageIds(saved.getValue(BLANKS))
        check(ids.size == 2 && ids[0] != ids[1])
        return Library(saved, blobs, BlankSheets(BLANKS, ids[0], ids[1]), loseFile)
    }

    /** A 200-page notebook with four lines of writing on every page, in a project of its own. */
    fun largeNotebook(pages: Int = 200): Doc = Doc(id = LARGE, title = "Long notebook", project = "Performance",
        pages = pages, strokes = (0 until pages).flatMap { page ->
            (0 until 4).map { row ->
                val order = page * 4L + row + 1
                stroke("fx-large-$page-$row", word(100f, 180f + row * 60, 10 + (page + row) % 7), order, page = page)
            }
        })
}
