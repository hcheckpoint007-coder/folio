package folio

import org.junit.Assume.assumeTrue
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.*
import kotlin.test.Test

/**
 * Writes the invented library used for screenshots, recordings and timing. Only runs when FOLIO_DEMO_DIR
 * names a new folder. Every note, paper and name here is made up.
 */
class DemoLibrary {
    private val ink = 0xff202622.toInt(); private val blue = 0xff2458a6.toInt(); private val red = 0xffb3452f.toInt()
    private val glyphs = mapOf(
        'a' to "90,-90 40,-100 5,-55 25,-5 70,-15 90,-80 90,-10 110,0", 'c' to "90,-80 50,-100 10,-60 20,-10 60,0 100,-20",
        'd' to "90,-80 50,-100 10,-50 30,-2 75,-20 95,-190 95,-10 112,0", 'e' to "10,-50 85,-55 75,-95 40,-100 8,-50 30,-3 95,-15",
        'f' to "80,-180 50,-190 40,-120 38,0|10,-100 75,-105", 'g' to "90,-85 45,-100 8,-50 40,-8 88,-70 85,60 40,85 5,60",
        'i' to "30,-95 30,-10 55,0|32,-140 34,-137", 'k' to "15,-190 18,0|80,-95 22,-45 85,0", 'l' to "20,-20 55,-170 35,-195 20,-150 25,-15 60,0",
        'n' to "10,-95 15,0 20,-60 60,-100 80,-70 82,0", 'o' to "50,-100 8,-55 45,0 92,-45 50,-100", 'p' to "12,-95 15,85|15,-60 60,-100 92,-55 55,-5 18,-30",
        'r' to "10,-90 20,0 25,-60 60,-100 90,-85", 's' to "85,-85 50,-100 20,-75 70,-45 75,-10 35,0 5,-15", 't' to "45,-170 40,-15 70,0|10,-105 80,-110",
        'u' to "10,-95 15,-15 50,0 80,-30 85,-95 85,-5 105,0", 'v' to "10,-95 45,0 85,-95", 'w' to "5,-95 25,0 50,-70 75,0 98,-95", 'y' to "10,-95 45,-15|92,-95 30,90")

    private inner class Sheet(val prefix: String, val page: Int = 0) {
        val strokes = mutableListOf<Stroke>()
        fun line(points: List<Pair<Float, Float>>, color: Int = ink, width: Float = 2.4f, said: String = "", tool: Tool = Tool.FOUNTAIN) {
            val smooth = mutableListOf<Pair<Float, Float>>()
            for (i in 0 until points.lastIndex) {
                val a = points[max(0, i - 1)]; val b = points[i]; val c = points[i + 1]; val d = points[min(points.lastIndex, i + 2)]
                for (k in 0 until 8) { val t = k / 8f
                    fun f(p: Float, q: Float, r: Float, s: Float) = .5f * (2 * q + (r - p) * t + (2 * p - 5 * q + 4 * r - s) * t * t + (3 * q - p - 3 * r + s) * t * t * t)
                    smooth += f(a.first, b.first, c.first, d.first) to f(a.second, b.second, c.second, d.second) }
            }
            smooth += points.last()
            val n = strokes.size
            strokes += Stroke("$prefix-$n", page = page, tool = tool, color = color, width = width, order = n.toLong(), transcript = said, samples = smooth.mapIndexed { i, p ->
                val t = i / max(1f, smooth.lastIndex.toFloat())
                Sample(p.first + .5f * sin(i * .7f + n), p.second + .5f * cos(i * .6f + n * 2), i * 6L, .3f + .35f * sin(t * PI.toFloat()), .4f, .9f)
            })
        }
        fun word(text: String, x: Float, y: Float, size: Float = .2f, color: Int = ink) {
            var at = x
            text.forEachIndexed { n, ch ->
                glyphs[ch]?.split("|")?.forEachIndexed { part, path -> line(path.split(" ").map { val (a, b) = it.split(","); at + a.toFloat() * size to y + b.toFloat() * size + sin(n * 1.7f) }, color, 2.1f, if (n == 0 && part == 0) text else "") }
                at += if (ch == ' ') 70 * size else (if (ch in "il") 72 else 118) * size
            }
        }
    }
    private fun graph(prefix: String): List<Stroke> = Sheet(prefix).apply {
        line(listOf(120f to 70f, 118f to 200f, 121f to 390f)); line(listOf(118f to 390f, 360f to 392f, 660f to 388f))
        line(listOf(112f to 82f, 120f to 66f, 129f to 83f)); line(listOf(648f to 379f, 664f to 388f, 648f to 399f))
        line((0..16).map { i -> 130f + i * 31 to 385 - 290 * exp(-i / 4.2f) }, red, 2.8f)
        val kept = mutableListOf<Pair<Float, Float>>(); var top = 290f
        for (review in 0..3) { for (i in 0..6) kept += 130f + review * 124 + i * 20 to 385 - top * exp(-i / (7f + review * 6)); top = 290f - review * 4 }
        line(kept, blue, 2.8f)
        for (review in 1..3) { val x = 130f + review * 124; line(listOf(x to 396f, x + 1 to 408f), blue, 2.2f) }
        word("recall", 132f, 58f); word("days", 600f, 432f); word("reread", 470f, 342f, color = red); word("retrieve", 470f, 104f, color = blue)
    }.strokes

    private class Paper(val title: String, val pages: List<List<String>>)
    private fun pdf(paper: Paper): ByteArray {
        val objects = mutableListOf("<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [${paper.pages.indices.joinToString(" ") { "${5 + it * 2} 0 R" }}] /Count ${paper.pages.size} >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman >>", "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Bold >>")
        paper.pages.forEachIndexed { i, lines ->
            val content = buildString {
                fun text(x: Int, y: Int, size: Int, s: String, font: Int = 1) { append("BT /F$font $size Tf $x $y Td (${s.replace("(", "\\(").replace(")", "\\)")}) Tj ET\n") }
                if (i == 0) { text(72, 690, 20, paper.title, 2); text(72, 668, 11, "Invented sample paper for Folio") }
                lines.forEachIndexed { n, s -> if (s.startsWith("#")) text(72, 630 - n * 18, 13, s.drop(1), 2) else text(72, 630 - n * 18, 12, s) }
                text(300, 40, 10, "${i + 1}")
            }
            objects += "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> /Contents ${6 + i * 2} 0 R >>"
            objects += "<< /Length ${content.length} >>\nstream\n${content}endstream"
        }
        val out = StringBuilder("%PDF-1.4\n"); val at = objects.mapIndexed { i, o -> out.length.also { out.append("${i + 1} 0 obj\n$o\nendobj\n") } }; val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n"); at.forEach { out.append("%010d 00000 n \n".format(it)) }
        return out.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n").toString().toByteArray(Charsets.ISO_8859_1)
    }
    /** A whole line of the sample paper, as a highlight the tablet would have made. */
    private fun mark(id: String, paper: Doc, page: Int, lines: IntRange, text: List<String>, role: String, claim: String, comment: String = "") = Excerpt(id = id, sourceId = paper.id, hash = paper.pdfHash!!, page = page, label = "${page + 1}",
        rects = lines.map { n -> val y = 792 - (630 - n * 18); Rect(70 / 612f, (y - 11) / 792f, (74 + text[n].length * 5.15f) / 612, (y + 4) / 792f) }, quote = lines.joinToString("\n") { text[it] }, context = lines.joinToString("\n") { text[it] }, role = role, claim = claim, comment = comment)

    @Test fun write() {
        val place = System.getenv("FOLIO_DEMO_DIR"); assumeTrue(place != null); val root = File(place); require(!root.exists() || root.list()!!.isEmpty()) { "Use a new folder" }; root.mkdirs()
        val extra = System.getenv("FOLIO_DEMO_EXTRA")?.toInt() ?: 0
        Store(root).use { store ->
            val record = Store::class.java.declaredMethods.single { it.name == "record" }.apply { isAccessible = true }
            val project = Store::class.java.declaredMethods.single { it.name == "project" && it.parameterCount == 2 }.apply { isAccessible = true }
            fun put(d: Doc, hoursAgo: Double) { val stamp = System.currentTimeMillis() - (hoursAgo * TimeUnit.HOURS.toMillis(1)).toLong(); record.invoke(store, d, emptyList<String>(), Edit.CREATE, store.device, stamp); project.invoke(store, d.id, null) }
            fun paper(id: String, title: String, project: String, pages: List<List<String>>, source: Source, tags: List<String> = emptyList()): Doc { val hash = store.putBlob(pdf(Paper(title, pages)).inputStream())
                return Doc(id = id, title = title, kind = Kind.PDF, project = project, pdfHash = hash, pages = pages.size, pageText = pages.mapIndexed { i, l -> ((if (i == 0) listOf(title) else emptyList()) + l).joinToString("\n") { it.removePrefix("#") } }, source = source, tags = tags) }
            val recall = listOf(
                listOf("#Summary", "Two groups studied the same short text. One group read it again. The", "other closed the page and wrote down what they could remember.", "", "#What happened", "After five minutes the groups scored about the same.", "After one week, the group that recalled the text remembered more of it.", "Reading again felt easier, and people were more confident about it.", "", "#Why it might work", "Recalling something is a form of practice. It also shows what is missing,", "so the next reading has a purpose."),
                listOf("#Limits", "The text was short and the groups were small.", "We did not test whether recall helps people apply an idea somewhere new.", "", "#Next steps", "Repeat the comparison with longer passages and a delay of one month."))
            val cog = "Cognitive Science"; val ai = "AI Research"; val writing = "Writing"
            var study = paper("demo-recall", "Recall and rereading after one week", cog, recall, Source(author = "Sample, A.", date = "2026", citeKey = "sample2026recall"), listOf("reading-queue", "memory"))
            study = study.copy(excerpts = listOf(
                mark("demo-week", study, 0, 6..6, recall[0], "Support", "Recall lasts longer than rereading", "The gap only shows after a delay."),
                mark("demo-easy", study, 0, 7..7, recall[0], "Conflict", "Rereading feels like learning"),
                mark("demo-transfer", study, 1, 2..2, recall[1], "Question", "Recall lasts longer than rereading", "Ask about transfer on Friday.")))
            val sheet = Doc(id = "demo-graph", title = "Forgetting curve", kind = Kind.CANVAS, project = cog, strokes = graph("demo-ink"))
            val quoteLine = recall[0][6]
            put(study, 3.0); put(sheet, 2.0)
            put(Doc(id = "demo-attention", title = "Attention and memory", project = cog, pinned = true, tags = listOf("memory", "seminar"), text = """
                |What we attend to decides what we can later recall. These notes connect the two, with the recall study as the main example.
                |
                |## Recall changes the memory
                |
                |Bringing an idea back without looking is harder than reading it again, and that effort seems to be the point. Each attempt strengthens the route back to the idea.
                |
                |> $quoteLine
                |
                |[sample2026recall, p. 1](folio://excerpt/demo-week)
                |
                |The drawing shows how I expect the two habits to diverge. Each small mark on the axis is one attempt to recall.
                |
                |[Recall against rereading](folio://stroke/demo-ink-0)
                |
                |## What to try this week
                |
                |- [x] Close the book after each section and write three lines
                |- [ ] Wait a day before checking them
                |- [ ] Compare with [Why retrieval beats rereading](folio://doc/demo-retrieval)
                |
                |If the gap is real, it should grow with the delay. A simple model is ${'$'}R = e^{-t/s}${'$'}, where a larger ${'$'}s${'$'} means a slower loss.
                |""".trimMargin()), .4)
            put(Doc(id = "demo-retrieval", title = "Why retrieval beats rereading", project = cog, tags = listOf("memory"), text = "Rereading is comfortable because the words look familiar. Familiar isn’t the same as known.\n\n## The test\n\nClose the page. If I can explain it, I know it. If I can’t, I’ve found what to read next.\n\nSee the [sample study](folio://doc/demo-recall) and [Attention and memory](folio://doc/demo-attention).\n"), 5.0)
            put(Doc(id = "demo-friday", title = "Open questions for Friday", project = cog, tags = listOf("seminar"), text = "1. Does recall help when the question changes?\n2. How long is too long between attempts?\n3. Would drawing count as recall?\n\n- [ ] Bring the [forgetting curve](folio://doc/demo-graph)\n- [ ] Print the second page of the study\n"), 26.0)
            put(Doc(id = "demo-telugu", title = "జ్ఞాపకం గురించి", project = cog, text = "చదివిన తర్వాత పుస్తకం మూసి, గుర్తున్నది రాయడం మంచి అభ్యాసం.\n"), 30.0)
            val notes = listOf(listOf("#Question", "When a model cites a passage, does the passage say what the answer says?", "", "#Method", "We compare each cited line with the claim it is meant to support.", "A reader marks it as supported, partly supported or unrelated.", "", "#Result", "Short quotations made checking faster than page references alone."))
            put(paper("demo-evidence", "Checking answers against their sources", ai, notes, Source(author = "Sample, B.", date = "2026", citeKey = "sample2026checking"), listOf("reading-queue")), 50.0)
            put(Doc(id = "demo-eval", title = "How to check a cited answer", project = ai, text = "Read the quotation before the answer. Then ask one question: would I have written this claim from this passage?\n\n| Check | Keep if |\n| --- | --- |\n| Quote | It is on the page |\n| Claim | The quote supports it |\n| Gap | It is stated |\n"), 52.0)
            put(Doc(id = "demo-small", title = "Small models on a laptop", project = ai, text = "Notes on running a small model locally.\n\n```\nollama list\n```\n\nPrivate notes stay on this Mac, so a local model is the only one that can read them.\n", localOnly = true), 120.0)
            put(Doc(id = "demo-draft", title = "Study less, remember more", kind = Kind.DRAFT, project = writing, text = "Most of us study by reading again. It’s pleasant, and it doesn’t last.\n\n## A better habit\n\nAfter a week, people who recalled a short text remembered more of it [sample2026recall, p. 1](folio://excerpt/demo-week).\n\n## References\n\n- Sample, A. (2026). *Recall and rereading after one week*.\n"), 170.0)
            put(Doc(id = "demo-outline", title = "Essay outline", project = writing, text = "- Opening scene in a library\n- The easy habit\n- The harder one\n- What a week changes\n"), 400.0)
            put(Doc(id = "demo-old", title = "Reading log from spring", project = writing, text = "Short entries, one per sitting.\n"), 5200.0)
            put(Doc(id = "demo-trash", title = "Duplicate outline", project = writing, text = "Not needed.\n", deleted = true), 300.0)
            for (i in 1..extra) put(Doc(id = "demo-extra-$i", title = "Reading note $i", project = listOf(cog, ai, writing)[i % 3], tags = listOf("extra"), text = "Entry $i. " + "Recall the main idea, then check it against the page. ".repeat(12) + "\n\n## Detail $i\n\n" + "A short paragraph that search has to look through. ".repeat(20)), 24.0 * 8 + i * 5.0)
            store.rebuildIndex()
        }
    }
}
