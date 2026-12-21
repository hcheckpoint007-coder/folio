package folio

import java.io.InputStream
import kotlin.math.exp
import kotlin.math.sin

/**
 * A small, entirely synthetic study for demonstrations and screenshots: three projects, a paper with
 * one captured passage, a note with a handwritten graph and a draft that quotes the paper and shows
 * the graph. Every word, number and line is invented here. It never replaces anyone's notes: it is
 * added only on request, and only documents that are not already present are written.
 */
internal object Demo {
    const val COGNITION = "Cognitive Science"
    const val AI = "AI Research"
    const val WRITING = "Writing"
    const val QUOTE = "Pupils who tested themselves recalled more a week later."
    private val lines = listOf(
        "Testing and rereading",
        "An illustrative classroom comparison",
        "Two groups studied the same short passage for ten minutes.",
        "One group reread it twice. The other wrote what they remembered.",
        QUOTE,
        "Rereading felt easier and gave more confidence on the day.",
        "The numbers below are invented to show the shape of the result.",
        "Recall after one week     /     illustrative"
    )

    /** One page in the same small PDF form as the sample paper: fixed ASCII text and base 14 fonts. */
    fun paper(): ByteArray {
        val content = buildString {
            fun text(x: Int, top: Int, size: Int, s: String, font: Int = 1) = append("BT /F$font $size Tf $x ${768 - top} Td ($s) Tj ET\n")
            append("0.24 0.3 0.52 rg 0.24 0.3 0.52 RG\n")
            text(60, 55, 10, "FOLIO     /     DEMO STUDY                                         SYNTHETIC", 2)
            append("0.7 w 60 695 m 516 695 l S\n0.12 0.13 0.16 rg\n")
            text(60, 119, 30, lines[0]); text(60, 148, 13, lines[1], 2)
            text(60, 192, 14, lines[2]); text(60, 213, 14, lines[3]); text(60, 258, 15, lines[4])
            text(60, 301, 14, lines[5]); text(60, 322, 14, lines[6])
            append("0.94 0.95 0.97 rg 60 150 456 245 re f 0.24 0.3 0.52 rg\n")
            text(82, 405, 12, lines[7], 2)
            append("0.24 0.3 0.52 rg 150 230 90 120 re f 0.62 0.66 0.74 rg 330 230 90 70 re f\n")
            text(160, 560, 11, "Testing", 2); text(342, 560, 11, "Rereading", 2)
            text(60, 716, 10, "Folio     /     2026     /     Invented for demonstration", 2)
        }
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [5 0 R] /Count 1 >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 576 768] /Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> /Contents 6 0 R >>",
            "<< /Length ${content.length} >>\nstream\n${content}endstream"
        )
        val pdf = StringBuilder("%PDF-1.4\n")
        val offsets = objects.mapIndexed { i, body -> pdf.length.also { pdf.append("${i + 1} 0 obj\n$body\nendobj\n") } }
        val xref = pdf.length
        pdf.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { pdf.append(it.toString().padStart(10, '0')).append(" 00000 n \n") }
        pdf.append("trailer\n<< /Root 1 0 R /Size ${objects.size + 1} >>\nstartxref\n$xref\n%%EOF\n")
        return pdf.toString().toByteArray(Charsets.US_ASCII)
    }

    /** A hand-drawn graph: two axes, two curves and a label tick, as one group of editable strokes. */
    fun graph(): List<Stroke> {
        var order = 0L
        fun line(id: String, points: List<Pair<Float, Float>>, color: Int = 0xff202622.toInt(), width: Float = 2.2f) = Stroke(
            id = id, page = 0, tool = Tool.FOUNTAIN, color = color, width = width, order = ++order, group = "demo-graph",
            samples = points.mapIndexed { i, (x, y) -> Sample(x, y, i * 9L, .45f + .2f * sin(i / 6f)) }
        )
        fun path(x0: Float, y0: Float, x1: Float, y1: Float, n: Int = 18) =
            (0..n).map { i -> val t = i / n.toFloat(); (x0 + (x1 - x0) * t + .6f * sin(t * 9f)) to (y0 + (y1 - y0) * t + .5f * sin(t * 7f)) }
        val left = 120f; val bottom = 520f
        return listOf(
            line("demo-graph-ink", path(left, bottom, left, 300f)),
            line("demo-graph-x", path(left, bottom, 560f, bottom)),
            // Retrieval keeps more over the week; rereading falls away.
            line("demo-graph-retrieval", (0..40).map { i -> val t = i / 40f; (left + 10 + 420 * t) to (bottom - 190 * exp(-.6f * t) - 30) },
                0xff2f5fb3.toInt(), 2.6f),
            line("demo-graph-rereading", (0..40).map { i -> val t = i / 40f; (left + 10 + 420 * t) to (bottom - 190 * exp(-2.2f * t) - 12) },
                0xffb3562f.toInt(), 2.6f),
            line("demo-graph-tick", path(left + 430, bottom - 6, left + 430, bottom + 6, 4))
        )
    }

    fun documents(store: (InputStream) -> String): List<Doc> {
        val hash = store(paper().inputStream())
        val passage = Excerpt(
            id = "demo-quote", sourceId = "demo-paper", hash = hash, page = 0, label = "1",
            rects = listOf(Rect(60f / 576, 243f / 768, 470f / 576, 264f / 768)), quote = QUOTE,
            context = lines[3], comment = "The effect lasts a week here.", role = "Support",
            claim = "Does testing help more than rereading?"
        )
        val paper = Doc(
            id = "demo-paper", title = lines[0], project = COGNITION, notebook = "Reading", kind = Kind.PDF,
            pdfHash = hash, pages = 1, pageText = listOf(lines.joinToString("\n")),
            source = Source(author = "Folio demo", date = "2026", citeKey = "FolioDemo2026"),
            tags = listOf("demo"), excerpts = listOf(passage)
        )
        val graph = Doc(
            id = "demo-retrieval", title = "Why retrieval beats rereading", project = COGNITION, notebook = "Notes",
            tags = listOf("demo", "memory"), strokes = graph(),
            text = "Rereading feels fluent, so it feels like learning. Writing out what you remember is slower " +
                "and less comfortable, and it is the version that lasts.\n\n" +
                "[Testing and rereading, p. 1](folio://excerpt/demo-quote)"
        )
        val questions = Doc(
            id = "demo-questions", title = "Open questions for Friday", project = AI, notebook = "Notes",
            tags = listOf("demo"),
            text = "- [ ] Does spacing matter as much as testing for short passages?\n" +
                "- [ ] Would a summarising assistant help, or replace the effort that makes recall work?\n" +
                "- [x] Find a second study with a different age group.\n"
        )
        val draft = Doc(
            id = "demo-attention", title = "Attention and memory", project = WRITING, kind = Kind.DRAFT,
            notebook = "Drafts", tags = listOf("demo", "memory"), pinned = true,
            text = """*18 December 2026*

# Attention and memory

What we attend to is what we can later bring back. This draft collects what the readings say about the effort of remembering, and why it helps.

## What retrieval changes

> $QUOTE

[Testing and rereading, p. 1](folio://excerpt/demo-quote)

The sketch below is from the tablet: recall over a week for each way of studying.

[Recall after testing and after rereading](folio://stroke/demo-graph-ink)

## What this means for study

Bringing a fact back strengthens it more than seeing it again. Rereading still has a use: it is quick, and it shows what is there to learn. It should come before the effort, not instead of it.

The next section will look at whether the same holds for spaced practice, and for passages longer than a page.
"""
        )
        return listOf(draft, graph, questions, paper)
    }
}
