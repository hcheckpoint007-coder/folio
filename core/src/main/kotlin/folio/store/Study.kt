package folio

import java.io.InputStream
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** A plain single-stroke hand, drawn for Folio. It makes editable synthetic ink for samples and tests, never a font. */
object Hand {
    private class Glyph(val width: Float, val strokes: List<List<Point>>)
    // Each line: the letter, its width, then pen strokes as x,y points. The baseline is 10 and a small letter is 10 high.
    private const val SHAPES = """
a 8 7,1.5 4,0 1,2.5 .2,6 2,9.6 5,9 7,5 7.6,1 7.4,6 8.6,9.8
b 7.4 1,-8 .8,0 .6,9 .8,5 3.5,1 6.4,2.5 6.6,7 4,9.9 .9,8.6
c 6.6 6.2,1.8 4,0 1.2,2 .3,6 2,9.6 4.6,9.6 6.6,8
d 8 6.6,2 4,.4 1,3 .4,7 2.4,9.8 5.2,8.6 6.8,4 7.6,-8 7.2,4 8.2,9.8
e 6.8 .8,5.4 4,5 5.8,3 4.6,.3 2,.8 .4,4.4 1,8.4 3.6,9.9 6.6,8.2
f 5.4 6.4,-6.4 4.6,-8.4 2.6,-6 2.2,0 1.9,10 / -.2,.6 2,.3 5,0
g 7.8 7,1.8 4.4,0 1.2,2 .5,6 2.4,9 5,8 7,3 7.4,1 7,10 5.4,16.4 2,17 .2,14.6
h 7.6 1.2,-8 .9,1 .7,10 1.2,5 3.8,1.2 6,1.8 6.4,5 6.6,9.8
i 3.4 1.4,.6 1.1,5 1.3,9 2.6,9.8 / 1.9,-3.6 2.1,-3.2
j 4 2.6,.6 2.4,8 1.8,14.6 -.4,16.4 -2,14.8 / 3,-3.6 3.2,-3.2
k 7 1.2,-8 .8,1 .7,10 / 6,.6 3.2,3.6 1.2,5.4 3.6,7 6.4,10
l 3.2 1.6,-8 1.2,0 1.2,8 2.6,9.8
m 11.6 .8,.4 .8,5 .7,9.9 1.2,4.4 3.4,.8 5,2 5.2,9.8 5.6,4.4 7.8,.8 9.6,2 9.8,7 10.4,9.8
n 7.4 .9,.4 .8,5 .7,9.9 1.3,4.6 3.8,.8 5.8,2 6,6 6.6,9.8
o 7.4 4,0 1.2,1.8 .3,5.6 1.8,9.4 4.6,9.6 6.6,6.4 6.2,2 3.6,.1
p 7.6 1,.6 1,8 .6,17 1,6 2.8,1 5.4,.6 6.8,3.8 5.8,8 3.2,9.6 1.1,7.8
q 7.8 6.8,1.8 4.2,0 1.2,2.4 .5,6.2 2.6,9.2 5,7.8 6.8,3 7,1 6.8,9 6.6,16.8 8.4,14.4
r 5.6 .9,.5 .9,5 .8,9.9 1.4,4.4 3,1.4 5.4,.9
s 6.2 5.4,1.4 3.4,0 1.2,1.4 1.8,4 4.6,5.8 5,8.4 2.8,9.9 .4,8.4
t 5.2 2.4,-5.6 2,2 1.9,8 3.2,9.9 4.8,9 / -.2,.4 2,0 4.8,-.3
u 7.6 .8,.4 .6,5 1.4,9.2 4,9.4 6,5.6 6.4,.6 6.2,6 7.4,9.8
v 6.6 .4,.4 1.8,5.4 3,9.8 4.8,4.6 6,.3
w 10 .4,.4 1.4,6 2.6,9.8 4.4,4 5,2.4 5.6,6.4 7,9.7 8.6,4.6 9.4,.3
x 6.8 .6,.6 3.2,5 6,9.8 / 6,.4 3,5.2 .4,9.8
y 7 .6,.4 1,4.6 2.8,7.6 5.2,5.4 6.4,.4 5.6,8 4,15 1.6,17 0,15
z 6.6 .6,.8 3.6,.6 6,.6 3,5.2 .4,9.6 3.4,9.4 6.4,9.4
S 8 7,-5.6 4.6,-8 1.6,-6.6 1.4,-2.8 4.4,.4 7,3.6 6.2,8 3,10 .2,8
R 8.4 1,-8 1,1 .9,10 / .4,-7 4,-8.4 7,-5.6 5.6,-1.6 1.2,.4 4.4,4.6 8,10
W 12 .4,-8 2,2 3.4,9.8 5.6,0 6.4,-4 7.4,3 9,9.7 11,0 11.8,-8
0 8 4.4,-8 1.2,-5 .4,1 1.6,8 4.4,10 7,6 7.2,-1 5.8,-6.6 3.8,-8
1 5 .8,-4.6 2.6,-7.6 2.9,-8 2.7,1 2.6,10
2 8 .8,-5 3.4,-8 6.6,-6 5.8,-1 2.6,5 .4,9.6 4,9.2 7.4,9.6
3 7.6 .8,-6.8 4,-8 6.4,-5 4.6,-1 2.6,.2 5.6,1.4 6.8,5.6 4.4,9.6 .6,8.6
4 8 4.6,-8 2.4,-2 .4,3.4 4,3.2 7.8,2.6 / 5.9,-2.6 5.7,4 5.5,10
5 7.6 6.6,-8 3.6,-7.8 1.6,-7.4 1,-.8 4,-1.6 6.8,1.4 6,7.4 3,10 .4,8.4
6 7.6 5.6,-8 2.4,-3.4 .6,3 1.4,8.6 4.2,9.9 6.8,6.6 5.4,2.2 2.4,2.4 .8,5.4
7 7.4 .4,-7.4 3.6,-7.8 7,-7.6 4.6,0 2.6,10
8 7.8 6.4,-5.6 4,-8 1.6,-5.4 3.2,-1.4 6.4,2.6 6.4,7.8 3.6,10 1,7 2.6,2 5.6,-2 6.6,-5.4
9 7.6 6.6,-4 4.2,-8 1.2,-5.4 1.8,-.8 4.6,-.6 6.6,-4.6 6.2,3 5,10
? 7 .6,-5 2.6,-8 5.8,-7 6,-3.4 3.4,.6 2.9,4 / 2.7,9 3,9.5
. 2.6 1,9.4 1.3,9.8
, 2.6 1.4,9 1.2,11.6
% 10 8.6,-7.6 4.8,1 1,9.8 / 2.6,-7.4 .8,-5 2.4,-2.8 4,-5 2.6,-7.4 / 7.8,4.4 6,6.8 7.6,9.4 9.4,7 7.8,4.4
- 6 .8,3.6 3,3.4 5.2,3.5
= 7 .6,2 3,1.9 6.2,1.8 / .6,5.8 3,5.7 6.2,5.6
+ 6.4 .6,3.6 3.2,3.5 5.8,3.4 / 3.2,.8 3.1,3.5 3.2,6.4
( 4 3.4,-7 1.4,-3 .6,2 1,7 2,10.4 3.4,12.6
) 4 .6,-7 2.6,-3 3.4,2 3,7 2,10.4 .6,12.6
² 4.6 .5,-5 1.6,-7.2 3.4,-7.2 4,-5.4 2.6,-3.4 .4,-.9 4.2,-1"""
    private val glyphs: Map<Char, Glyph> = SHAPES.trim('\n').lines().associate { line ->
        val (letter, width, shape) = line.split(' ', limit = 3)
        letter[0] to Glyph(width.toFloat(), shape.split('/').map { s ->
            s.trim().split(' ').map { p -> p.split(',').let { Point(it[0].toFloat(), it[1].toFloat()) } }
        })
    }

    /** A smooth line through every point. */
    private fun smooth(p: List<Point>): List<Point> {
        if (p.size < 3) return p
        val q = listOf(p.first()) + p + p.last()
        return (1..q.size - 3).flatMap { i ->
            (0 until 6).map { k ->
                val t = k / 6f
                fun at(a: Float, b: Float, c: Float, d: Float) =
                    .5f * (2 * b + (c - a) * t + (2 * a - 5 * b + 4 * c - d) * t * t + (3 * b - 3 * c + d - a) * t * t * t)
                Point(at(q[i - 1].x, q[i].x, q[i + 1].x, q[i + 2].x), at(q[i - 1].y, q[i].y, q[i + 1].y, q[i + 2].y))
            }
        } + p.last()
    }

    /** Writes [text] with its baseline at [y]. The first stroke carries [transcript], as a reviewed transcription does. */
    fun write(text: String, x: Float, y: Float, scale: Float = 1.5f, id: String, order: Long = 0, page: Int = 0,
              color: Int = 0xff202321.toInt(), width: Float = 1.9f, transcript: String = "", group: String? = null, seed: Int = 4): List<Stroke> {
        val random = Random(seed)
        fun about(amount: Float) = (random.nextFloat() - .5f) * 2 * amount
        var at = x
        val out = mutableListOf<Stroke>()
        text.forEachIndexed { i, c ->
            val glyph = glyphs[c]
            if (glyph == null) { at += 5.5f * scale; return@forEachIndexed }
            val lift = about(.5f) + .25f * sin(at / 90 + i); val size = 1 + about(.05f)
            for (s in glyph.strokes) {
                val line = smooth(s)
                out.add(Stroke(id = "$id-${out.size}", page = page, tool = Tool.FOUNTAIN, color = color, width = width, order = order + out.size, group = group,
                    transcript = if (out.isEmpty()) transcript else "", samples = line.mapIndexed { k, p ->
                        Sample(at + (p.x + .1f * (10 - p.y)) * scale * size, y + (p.y * size - 10 + lift) * scale, k * 7L, .42f + .22f * sin(k * 3f / line.size + .4f))
                    }))
            }
            at += (glyph.width + 1.1f) * scale
        }
        return out
    }
}

/**
 * A small, fictional study made to try linking ideas to evidence: two short papers, a page of notes with a
 * drawn graph, a draft, and a corrected edition of the first paper that is added only when asked for.
 * Every word and number is invented. It is added only on request and never replaces a document.
 */
internal object Study {
    const val PROJECT = "Memory study"
    private const val A = "study-paper-a"; private const val B = "study-paper-b"; const val FIXED = "study-paper-a2"
    private const val CITED = "study-cited"
    internal const val FOOT = "Invented for the Folio sample. Not a real study."

    internal class Line(val x: Int, val top: Int, val size: Int, val text: String, val font: Int = 1)
    internal class Sheet(val lines: List<Line>, val rules: List<Pair<Int, Float>> = emptyList()) { 
        /** As a reader takes it in: what stands on one line is one line. */
        val text get() = lines.groupBy { it.top }.values.joinToString("\n") { row -> row.joinToString(" ") { it.text } }
    }

    internal fun opening(title: String, about: String, tag: String) = listOf(Line(60, 56, 9, tag, 2), Line(60, 112, 25, title), Line(60, 136, 12, about, 2))
    private fun table(top: Int, caption: String, a: Int, b: Int) = listOf(Line(60, top, 11, caption, 2),
        Line(72, top + 34, 12, "Retrieval practice", 2), Line(400, top + 34, 12, "$a%", 2), Line(72, top + 62, 12, "Rereading", 2), Line(400, top + 62, 12, "$b%", 2))
    private fun rules(top: Int) = listOf(top + 12 to 1.1f, top + 44 to .4f, top + 74 to 1.1f)

    private fun first(retrieval: Int) = listOf(
        Line(60, 92, 17, "Results"),
        Line(60, 128, 13, "After 24 hours, 40 participants recalled $retrieval% of items with"),
        Line(60, 147, 13, "retrieval practice and 58% with rereading."),
        Line(60, 178, 13, "Every participant studied the same passage for ten minutes. Half wrote"),
        Line(60, 197, 13, "down what they remembered; the others read it again.")) + table(252, "Table 1. Items recalled after 24 hours, 40 participants", retrieval, 58) + Line(60, 716, 9, FOOT, 2)

    private val start = listOf(Line(60, 188, 13, "Does writing down what you remember help more than reading again?"),
        Line(60, 207, 13, "We asked the question one day after a short lesson."), Line(60, 238, 13, "This sample shows the shape of a result, not a finding about people."))
    private val paperA = listOf(Sheet(opening("Recall after one day", "A short comparison of two ways to study", "SAMPLE A     2026") + start + Line(60, 716, 9, FOOT, 2)),
        Sheet(first(72), rules(252)))
    private val paperFixed = listOf(
        Sheet(opening("Recall after one day", "Corrected edition", "SAMPLE A     2027     CORRECTED") + start + Line(60, 716, 9, FOOT, 2)),
        Sheet(listOf(Line(60, 92, 17, "What changed"), Line(60, 128, 13, "Four answer sheets had been counted twice in the first edition."),
            Line(60, 147, 13, "The table and the text on the next page replace the earlier ones."), Line(60, 716, 9, FOOT, 2))),
        Sheet(first(62), rules(252)))
    private val paperB = listOf(Sheet(opening("Recall after a week", "The same two ways to study, seven days later", "SAMPLE B     2026") + listOf(
        Line(60, 188, 13, "A second group studied the same passage and came back later."), Line(60, 236, 17, "Results"),
        Line(60, 268, 13, "At seven days, 40 participants recalled 51% with retrieval practice"),
        Line(60, 287, 13, "and 50% with rereading. The study did not test longer intervals.")) + table(336, "Table 1. Items recalled after seven days, 40 participants", 51, 50) + Line(60, 716, 9, FOOT, 2), rules(336)))

    /** The same small PDF form as the other samples: ASCII text in two of the base 14 fonts. */
    internal fun pdf(sheets: List<Sheet>): ByteArray {
        val content = sheets.map { s ->
            buildString {
                append("0.09 0.4 0.36 RG 0.13 0.14 0.13 rg\n")
                for ((top, w) in s.rules) append("$w w 60 ${768 - top} m 516 ${768 - top} l S\n")
                for (l in s.lines) append("BT /F${l.font} ${l.size} Tf ${l.x} ${768 - l.top} Td (${l.text}) Tj ET\n")
            }
        }
        val kids = sheets.indices.joinToString(" ") { "${5 + it * 2} 0 R" }
        val objects = listOf("<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [$kids] /Count ${sheets.size} >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman >>", "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>") + content.flatMapIndexed { i, c -> listOf(
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 576 768] /Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> /Contents ${6 + i * 2} 0 R >>",
            "<< /Length ${c.length} >>\nstream\n${c}endstream") }
        val out = StringBuilder("%PDF-1.4\n")
        val offsets = objects.mapIndexed { i, body -> out.length.also { out.append("${i + 1} 0 obj\n$body\nendobj\n") } }
        val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { out.append(it.toString().padStart(10, '0')).append(" 00000 n \n") }
        out.append("trailer\n<< /Root 1 0 R /Size ${objects.size + 1} >>\nstartxref\n$xref\n%%EOF\n")
        return out.toString().toByteArray(Charsets.US_ASCII)
    }

    private fun graph(): List<Stroke> {
        var order = 100L
        fun line(id: String, points: List<Pair<Float, Float>>, color: Int = 0xff202321.toInt(), width: Float = 1.8f) = Stroke(id = "study-graph-$id", tool = Tool.FOUNTAIN,
            color = color, width = width, order = ++order, group = "study-graph", samples = points.mapIndexed { i, (x, y) -> Sample(x, y, i * 9L, .45f + .15f * sin(i / 6f)) })
        fun path(x0: Float, y0: Float, x1: Float, y1: Float, n: Int = 18) = (0..n).map { i -> val t = i / n.toFloat()
            (x0 + (x1 - x0) * t + .7f * sin(t * 9f)) to (y0 + (y1 - y0) * t + .6f * sin(t * 7f)) }
        val left = 96f; val low = 470f; val teal = 0xff17665c.toInt(); val rust = 0xffa4532f.toInt()
        // Heights follow the two papers: 72 and 58 after a day, 51 and 50 after a week, four units to a point.
        fun at(v: Float) = low - v * 2.6f
        fun fall(a: Float, b: Float, rate: Float) = (0..44).map { i -> val t = i / 44f
            (left + 60 + 300 * t) to (at(b + (a - b) * (exp(-rate * t) - exp(-rate)) / (1 - exp(-rate))) + .8f * sin(t * 11)) }
        return listOf(line("y", path(left, low, left - 2, 262f)), line("x", path(left, low, 500f, low + 2)),
            line("a", fall(72f, 51f, 2.6f), teal, 2.4f), line("b", fall(58f, 50f, 2.2f), rust, 2.4f),
            line("t1", path(left + 60, low - 5, left + 60, low + 6, 4)), line("t2", path(left + 360, low - 5, left + 360, low + 6, 4))) +
            Hand.write("1 day", left + 42, low + 30, 1.15f, "study-graph-day", 120, group = "study-graph") +
            Hand.write("1 week", left + 336, low + 30, 1.15f, "study-graph-week", 140, group = "study-graph") +
            Hand.write("retrieval", left + 120, at(72f) + 4, 1.2f, "study-graph-ra", 160, color = teal, group = "study-graph") +
            Hand.write("rereading", left + 92, at(50f) + 46, 1.2f, "study-graph-rb", 190, color = rust, group = "study-graph")
    }

    fun documents(store: (InputStream) -> String): List<Doc> {
        val a = store(pdf(paperA).inputStream()); val b = store(pdf(paperB).inputStream())
        val quote = "After 24 hours, 40 participants recalled 72% of items with retrieval practice and 58% with rereading."
        return listOf(
            Doc(id = "study-notes", title = "Does retrieval last?", project = PROJECT, notebook = "Notes", tags = listOf("sample"), pinned = true,
                strokes = Hand.write("Does retrieval last?".replace("D", "d"), 74f, 112f, 2.1f, "study-title", transcript = "Does retrieval last?") +
                    Hand.write("after a day it wins by", 76f, 178f, 1.45f, "study-line", 40, transcript = "after a day it wins by") +
                    Hand.write("14 points", 324f, 178f, 1.45f, "study-gap", 80) + graph() +
                    Hand.write("follow up if the gap", 548f, 404f, 1.3f, "study-rule", 300, transcript = "follow up if the gap is at least 10 points", group = "study-rule") +
                    Hand.write("is at least 10 points", 548f, 438f, 1.3f, "study-rule-b", 360, group = "study-rule")),
            Doc(id = "study-draft", title = "What lasts", project = PROJECT, notebook = "Writing", kind = Kind.DRAFT, tags = listOf("sample"),
                text = "# What lasts\n\nReading a page again feels like learning. Writing down what you remember is slower, and it may be what stays.\n\n" +
                    "Retrieval practice improves memory by 14% for at least a week in everyone. [Sample A 2026, p. 2](folio://excerpt/$CITED)\n\n" +
                    "The next section looks at sleep, which neither paper measured.\n"),
            Doc(id = A, title = "Recall after one day", project = PROJECT, notebook = "Reading", kind = Kind.PDF, pdfHash = a, pages = 2,
                pageText = paperA.map { it.text }, source = Source(author = "Sample A", date = "2026", doi = "10.5555/folio.sample.a", citeKey = "SampleA2026"), tags = listOf("sample"),
                excerpts = listOf(Excerpt(id = CITED, sourceId = A, hash = a, page = 1, label = "2", quote = quote, context = "Results", role = "Support",
                    rects = listOf(Rect(60f / 576, 117f / 768, 394f / 576, 132f / 768), Rect(60f / 576, 136f / 768, 288f / 576, 151f / 768))))),
            Doc(id = B, title = "Recall after a week", project = PROJECT, notebook = "Reading", kind = Kind.PDF, pdfHash = b, pages = 1,
                pageText = paperB.map { it.text }, source = Source(author = "Sample B", date = "2026", doi = "10.5555/folio.sample.b", citeKey = "SampleB2026"), tags = listOf("sample"))
        )
    }

    /** The edition that arrives later: the same work by its identifier, one changed number, and different page numbers. */
    fun corrected(store: (InputStream) -> String): Doc = Doc(id = FIXED, title = "Recall after one day, corrected", project = PROJECT, notebook = "Reading", kind = Kind.PDF,
        pdfHash = store(pdf(paperFixed).inputStream()), pages = 3, pageText = paperFixed.map { it.text }, tags = listOf("sample"),
        source = Source(author = "Sample A", date = "2027", doi = "10.5555/folio.sample.a", citeKey = "SampleA2027"))
}
