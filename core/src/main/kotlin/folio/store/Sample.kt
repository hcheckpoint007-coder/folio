package folio

import java.io.InputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val STUDY = "Sample · Field study"
private const val QUESTION = "Does the visit rate stay constant?"
private const val FIRST = "The feeder receives three visits per minute."
private const val SECOND = "The full watch gives a rate of 1.5 visits per minute."
private val paragraphs = listOf(
    listOf(
        "Counting the quiet minutes",
        "A short watch at a garden feeder",
        "Six visits occur in the first two minutes. Each landing counts as one",
        "visit, even when the same bird returns. The observer writes:",
        FIRST,
        "This calculation divides six landings by two minutes of observation.",
        "It describes the busy interval. Could we use it to predict what follows?",
        "Observation A     /     0 to 2 minutes"
    ),
    listOf(
        "A longer watch",
        "The same six visits, a different denominator",
        "The observer keeps the timer running for two more minutes. No birds",
        "land. The count remains at six until the end of minute four.",
        SECOND,
        "Keeping the quiet interval halves the average. This small example",
        "cannot tell us how often birds will return on another morning.",
        "Observation B     /     0 to 4 minutes"
    )
)

internal fun sampleDocuments(store: (InputStream) -> String): List<Doc> {
    val hash = store(samplePaper().inputStream())
    fun citation(page: Int, id: String, role: String, comment: String, width: Float) = Excerpt(
        id = id, sourceId = "sample-paper", hash = hash, page = page, label = (page + 1).toString(),
        rects = listOf(Rect(60f / 576, 243f / 768, (60 + width) / 576, 264f / 768)),
        quote = paragraphs[page][4], context = paragraphs[page][3], comment = comment,
        role = role, claim = QUESTION
    )
    val paper = Doc(
        id = "sample-paper", title = paragraphs[0][0], project = STUDY, notebook = "Reading",
        kind = Kind.PDF, pdfHash = hash, pages = 2, pageText = paragraphs.map { it.joinToString("\n") },
        source = Source(author = "Folio", date = "2026", citeKey = "Folio2026"),
        tags = listOf("sample", "observations"),
        excerpts = listOf(
            citation(0, "sample-support", "Support", "Only two minutes of observation.", 286f),
            citation(1, "sample-counter", "Conflict", "The extra two minutes change the average.", 332f)
        )
    )
    val notes = Doc(
        id = "sample-notes", title = "Intervals and averages", pinned = true, project = STUDY,
        notebook = "Field notes", tags = listOf("sample", "rates"), strokes = sampleInk(),
        text = "Counterexample — six visits in two minutes, then two quiet minutes. " +
            "The total stays at six while the average falls by half.\n\n" +
            "[Check the second observation](folio://excerpt/sample-counter)"
    )
    val draft = Doc(
        id = "sample-draft", title = "The hidden denominator", project = STUDY, kind = Kind.DRAFT,
        tags = listOf("sample", "rates"), notebook = "Writing",
        text = """# The hidden denominator

A count of six visits gives two different rates. What changed during the watch?

> $FIRST

[Folio 2026, p. 1](folio://excerpt/sample-support)

## Counting the pause

The observer watched for two more minutes. No bird landed. Over the full four minutes, six visits give an average of **1.5 per minute** [Folio 2026, p. 2](folio://excerpt/sample-counter).

The pause belongs in the denominator. [See the calculation](folio://doc/sample-notes).

- [ ] Repeat the watch at the same hour tomorrow.
"""
    )
    return listOf(notes, paper, draft)
}

// Original page-space pen paths. The graph shows the cumulative number of visits.
internal fun sampleInk(): List<Stroke> = buildList {
    val graphite = 0xff303e3c.toInt()
    val sea = 0xff17675c.toInt()
    val copper = 0xffae573b.toInt()
    fun draw(points: List<Pair<Float, Float>>, width: Float, color: Int, tool: Tool = Tool.PEN, label: String = "") {
        val pts = points.mapIndexed { i, point ->
            val p = i.toFloat() / maxOf(1, points.lastIndex)
            Sample(point.first, point.second, i * 8L, 0.24f + 0.7f * p, 0.5f, 1.1f)
        }
        add(Stroke("sample-ink-$size", tool = tool, samples = pts, width = width,
            color = color, order = size.toLong(), transcript = label))
    }
    fun line(vararg xy: Int, w: Float = 2.7f, c: Int = graphite, tool: Tool = Tool.PEN, label: String = "") {
        draw(xy.toList().chunked(2).map { it[0].toFloat() to it[1].toFloat() }, w, c, tool, label)
    }
    fun oval(x: Int, y: Int, rx: Int, ry: Int, color: Int) {
        draw((0..96).map {
            val t = it * PI / 46
            (x + rx * cos(t) - 3 * sin(t)).toFloat() to (y + ry * sin(t) + 2 * cos(t)).toFloat()
        }, 2.2f, color, Tool.FOUNTAIN)
    }
    fun six(x: Int, y: Int) {
        val points = listOf(23 to 0, 18 to 1, 11 to 7, 4 to 18, 1 to 28, 2 to 34, 6 to 39,
            13 to 40, 20 to 37, 23 to 30, 21 to 24, 17 to 21, 10 to 22, 4 to 26)
        draw(points.map { (dx, dy) -> (x + dx).toFloat() to (y + dy).toFloat() }, 3.3f, graphite, Tool.FOUNTAIN)
    }
    line(139, 102, 138, 197, 139, 313, 322, 312, 510, 314, 648, 312, w = 2f)
    line(129, 117, 139, 101, 148, 117, w = 2f)
    line(632, 305, 647, 312, 632, 320, w = 2f)
    line(131, 141, 145, 142, w = 2f)
    line(370, 305, 369, 322, w = 2f)
    line(596, 306, 597, 322, w = 2f)
    for (x in 160..355 step 22) line(x, 142, x + 10, 142, w = 1.3f, c = 0xff848e86.toInt(), tool = Tool.PENCIL)
    for (y in 153..293 step 21) line(369, y, 369, y + 10, w = 1.3f, c = 0xff848e86.toInt(), tool = Tool.PENCIL)
    line(140, 312, 166, 293, 194, 272, 218, 254, 245, 235, 268, 217, 299, 192, 330, 170, 369, 142,
        402, 141, 444, 142, 509, 141, 559, 142, 596, 141, w = 4.6f, c = sea, tool = Tool.FOUNTAIN,
        label = "Six visits by minute two. No more by minute four.")
    line(142, 311, 229, 279, 328, 241, 429, 204, 526, 168, 596, 142, w = 2.5f, c = copper)
    line(369, 142, w = 9f, c = sea)
    line(596, 142, w = 9f, c = copper)
    six(97, 119)
    line(359, 340, 362, 335, 368, 333, 375, 334, 377, 340, 374, 346, 356, 362, 379, 361)
    line(592, 333, 581, 353, 606, 352)
    line(601, 335, 596, 365)
    line(205, 452, 293, 451)
    line(417, 453, 499, 451)
    six(239, 397)
    six(445, 397)
    line(232, 477, 236, 471, 242, 468, 251, 468, 257, 472, 257, 479, 250, 489, 229, 508, 258, 506, w = 3.1f)
    line(449, 469, 431, 495, 467, 493, w = 3.1f)
    line(462, 470, 454, 510, w = 3.1f)
    for (x in listOf(316, 520)) {
        line(x, 445, x + 26, 444)
        line(x - 1, 457, x + 25, 456)
    }
    line(363, 436, 371, 430, 382, 431, 386, 437, 383, 444, 371, 451, 380, 450, 386, 455, 385, 463,
        379, 469, 370, 471, 362, 468, w = 3.4f, c = sea)
    val wash = 0x57eabb50
    line(562, 464, 647, 461, w = 14f, c = wash, tool = Tool.HIGHLIGHTER)
    line(581, 467, 631, 466, w = 11f, c = wash, tool = Tool.HIGHLIGHTER)
    line(563, 443, 577, 430, 571, 471, w = 3.3f, c = copper)
    line(593, 468, w = 5f, c = copper)
    line(635, 430, 613, 432, 608, 449, 615, 446, 625, 447, 631, 452, 631, 459, 626, 466, 618, 470, 608, 469,
        w = 3.3f, c = copper, label = "6/4 = 1.5")
    oval(604, 452, 55, 42, copper)
}

// Small, deterministic PDF 1.4 writer for these fixed ASCII pages only. Base 14
// font names refer to the reader's fonts and do not embed or redistribute them.
private fun samplePaper(): ByteArray {
    val objects = mutableListOf(
        "<< /Type /Catalog /Pages 2 0 R >>",
        "<< /Type /Pages /Kids [5 0 R 7 0 R] /Count 2 >>",
        "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman >>",
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"
    )
    paragraphs.forEachIndexed { index, lines ->
        val content = buildString {
            fun text(x: Int, top: Int, size: Int, s: String, font: Int = 1) {
                append("BT /F$font $size Tf $x ${768 - top} Td ($s) Tj ET\n")
            }
            append("0.09 0.4 0.36 rg 0.09 0.4 0.36 RG\n")
            text(60, 55, 10, "FOLIO     /     FIELD STUDY                                      SAMPLE     0${index + 1}", 2)
            append("0.7 w 60 695 m 516 695 l S\n")
            append("0.12 0.15 0.14 rg\n")
            text(60, 119, 30, lines[0])
            text(60, 148, 13, lines[1], 2)
            text(60, 192, 14, lines[2])
            text(60, 213, 14, lines[3])
            text(60, 258, 15, lines[4])
            text(60, 301, 14, lines[5])
            text(60, 322, 14, lines[6])
            append("0.94 0.95 0.93 rg 60 150 456 245 re f 0.09 0.4 0.36 rg\n")
            text(82, 405, 12, lines[7], 2)
            append("0.59 0.62 0.59 RG 0.9 w 113 320 m 113 200 l 475 200 l S\n")
            append("0.09 0.4 0.36 RG 2.4 w 113 200 m 286 310 l ")
            if (index == 1) append("459 310 l ")
            append("S\n")
            text(91, 462, 11, "6", 2)
            text(110, 586, 11, "0", 2)
            text(283, 586, 11, "2", 2)
            text(456, 586, 11, "4", 2)
            text(60, 645, 12, "Cumulative visits by minute. The same watch continues on page 2.".takeIf { index == 0 }
                ?: "Cumulative visits by minute. The last two minutes add no visits.")
            text(60, 716, 10, "Folio     /     2026     /     Illustrative data", 2)
            text(506, 716, 10, (index + 1).toString(), 2)
        }
        objects.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 576 768] " +
            "/Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> /Contents ${objects.size + 2} 0 R >>")
        objects.add("<< /Length ${content.length} >>\nstream\n${content}endstream")
    }
    val pdf = StringBuilder("%PDF-1.4\n")
    val offsets = objects.mapIndexed { i, body ->
        val offset = pdf.length
        pdf.append("${i + 1} 0 obj\n$body\nendobj\n")
        offset
    }
    val xref = pdf.length
    pdf.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
    offsets.forEach { pdf.append(it.toString().padStart(10, '0')).append(" 00000 n \n") }
    pdf.append("trailer\n<< /Root 1 0 R /Size ${objects.size + 1} >>\nstartxref\n$xref\n%%EOF\n")
    return pdf.toString().toByteArray(Charsets.US_ASCII)
}
