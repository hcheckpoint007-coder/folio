package folio.answer

import folio.*
import folio.research.*
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.*

class AnswerTest {
    private val reply = """
        ## What the two studies say
        Retrieval practice helped after one day. The gap was **14 percentage points** at 24 hours [E1].

        | Group | 24 hours | 7 days |
        |---|---:|---:|
        | Retrieval practice | 72% | 51% |
        | Rereading | 58% | 50% |

        > At seven days, 40 participants recalled 51% [E2]

        $$ d = \frac{72 - 58}{100} = 0.14 $$

        1. It does not show an effect for everyone.
           - Children were not tested.
        2. Longer intervals were not tested.

        ```chart
        type: line
        title: Recall
        y: %
        labels: 24 hours, 7 days
        Retrieval: 72, 51
        Rereading: 58, 50
        ```

        ```diagram
        Practice -> Recall: helps for a day
        Rereading -> Recall
        ```

        Calc: 72% - 58% = 14 percentage points

        Caution: One study is not enough.
    """.trimIndent()
    private val e1 = Source("E1", "After 24 hours, 40 participants recalled 72% of items with retrieval practice and 58% with rereading.", "Sample A 2026, p. 3", "a", "h1", "x1", 2)
    private val e2 = Source("E2", "At seven days, 40 participants recalled 51% with retrieval practice and 50% with rereading. The study did not test longer intervals.", "Sample B 2026, p. 5", "b", "h2")
    private fun answer(text: String = reply, whole: Boolean = true) = Answer("answer-0001", "Does it help?", doc = "note", sources = listOf(e1, e2), route = "Stand-in").reading(text, whole)

    @Test fun plainMarkdownBecomesPartsThatCanBeDrawn() {
        val parts = answer().sections.map { it.now.blocks.single() }
        assertEquals(listOf(Part.HEADING, Part.TEXT, Part.TABLE, Part.QUOTE, Part.EQUATION, Part.LIST, Part.CHART, Part.DIAGRAM, Part.CALCULATION, Part.CAUTION), parts.map { it.part })
        assertEquals(listOf("Group", "24 hours", "7 days"), parts[2].rows[0]); assertEquals(3, parts[2].rows.size)
        assertEquals(listOf(0, 1, 0), parts[5].items.map { it.depth }); assertEquals(1, parts[5].level)
        assertEquals(listOf("Retrieval", "72", "51"), parts[6].rows[1]); assertEquals(1, parts[6].level)
        assertEquals(listOf("Practice", "Recall", "helps for a day"), parts[7].rows[0]); assertEquals(3, parts[7].items.size)
        assertEquals("One study is not enough.", parts[9].text)
    }

    @Test fun everyBeginningOfAReplyCanBeReadAndEarlierSectionsKeepTheirIds() {
        val done = answer().sections
        for (n in 0..reply.length) { val a = answer(reply.take(n), false)
            for ((i, s) in a.sections.dropLast(1).withIndex()) { assertEquals("s${i + 1}", s.id); assertFalse(s.cut); if (i < a.sections.size - 2) assertEquals(done[i].now.blocks, s.now.blocks, "after $n letters") }
            if (a.sections.isNotEmpty()) assertTrue(a.sections.last().cut) }
    }

    @Test fun nothingAModelWritesIsRunOpenedOrLoaded() {
        val bad = "<script>alert(1)</script>Read [this](https://evil.example/x) and ![a picture](https://evil.example/p.png) <img src=x onerror=y>\n\n[Source](folio://doc/secret)\n\n```mermaid\nsequenceDiagram\nclick A \"https://evil.example\"\n```\n\n```chart\ntype: bar\nA: 1, fetch(1)\n```"
        val a = answer(bad); val all = a.sections.joinToString("\n") { it.words }
        assertFalse("<" in all, all); assertFalse("](http" in all); assertTrue("Read this and a picture" in all)
        assertEquals(Part.CODE, a.sections[2].now.blocks[0].part); assertEquals(Part.CODE, a.sections[3].now.blocks[0].part)
        val md = a.markdown(a.sections.map { it.id }); assertFalse("folio://doc/secret" in md, md); assertFalse("https://" in a.sections[0].words)
    }

    @Test fun sizesAreBoundedAndNothingFails() {
        for (t in listOf("", "\n\n", "|", "| a |\n|---|", "```", "```chart", "$$", "> ", "#", "- ", "\\[", "**", "[E1", "x".repeat(200_000), "- a\n".repeat(5000), "|a|\n|-|\n" + "|1|\n".repeat(900), (1..400).joinToString("\n\n"), "|" + "a|".repeat(30) + "\n|" + "-|".repeat(30) + "\n|" + "1|".repeat(30))) {
            val r = Reader.read(t); assertTrue(r.blocks.size <= Reader.MOST_BLOCKS); for (b in r.blocks) { assertTrue(b.rows.size <= Reader.MOST_ROWS + 1 && (b.rows.maxOfOrNull { it.size } ?: 0) <= Reader.MOST_POINTS + 1); Writer.markdown(b); Writer.plain(b) } }
        val start = System.nanoTime(); Reader.read(reply.repeat(60)); assertTrue(System.nanoTime() - start < 1_500_000_000, "A long answer is read in time to draw it")
        val rnd = java.util.Random(7); val bits = listOf("#", "*", "**", "`", "```", "|", "---", "$", "$$", "[E1]", "\n", "\n\n", "- ", "1. ", "> ", "a", "72%", "\\frac{", "}", "_", "<b>", "తెలుగు", "😀", "chart", ": ", "->")
        repeat(3000) { val t = (0..rnd.nextInt(30)).joinToString("") { bits[rnd.nextInt(bits.size)] }; for (b in Reader.read(t).blocks) { Reader.runs(b.text); Writer.markdown(b); Tex.read(b.text); Tex.plain(b.text) } }
    }

    @Test fun wordsInsideALine() {
        val r = Reader.runs("A **bold [E1]** and *thin* `x*y` with ${'$'}d_k${'$'} for ${'$'}5 and ${'$'}6 and 2*3*4 [E1, E2]")
        assertTrue(r.any { it.bold && it.cites == listOf("E1") }); assertEquals("thin", r.single { it.italic }.text); assertEquals("x*y", r.single { it.code }.text); assertEquals("d_k", r.single { it.math }.text)
        assertEquals(listOf("E1", "E2"), r.last().cites); assertTrue("2*3*4" in r.joinToString("") { it.text }); assertTrue("${'$'}5 and ${'$'}6" in r.joinToString("") { it.text })
    }

    @Test fun formulasAreReadForDrawingAndForWords() {
        assertEquals("d = (72 − 58)/100 = 0.14", Tex.plain("d = \\frac{72 - 58}{100} = 0.14"))
        assertEquals("softmax(QKᵀ/√dₖ)V", Tex.plain("\\mathrm{softmax}\\left(\\frac{QK^T}{\\sqrt{d_k}}\\right)V"))
        assertEquals("x = (−b ± √(b² − 4ac))/2a", Tex.plain("x = \\frac{-b \\pm \\sqrt{b^2-4ac}}{2a}"))
        val t = Tex.read("\\sum_{i=1}^{n} x_i"); assertTrue(t is Tex.Row && (t.of[0] as Tex.Script).let { !it.beside && it.up != null && it.down != null })
        val m = Tex.read("\\begin{pmatrix} 1 & 2 \\\\ 3 & 4 \\end{pmatrix}") as Tex.Grid; assertEquals(2, m.rows.size); assertEquals("(", m.open)
        assertEquals("\\unknown x", Tex.plain("\\unknown x").replace("\\unknownx", "\\unknown x")); assertTrue("ε" in Tex.plain("\\varepsilon")); Tex.read("{".repeat(5000)); Tex.read("\\frac".repeat(900))
    }

    @Test fun groupedNumbersAreComparedWholeAndTwoReadingsAreNotJudged() {
        fun said(source: String, t: String) = Answer("answer-0001", "Q", doc = "n", sources = listOf(Source("E1", source, "X", "x"))).reading(t, true).let { Check.of(it, it.sections[0]) }
        fun wrong(source: String, t: String) = said(source, t).filter { it.kind == Remark.Kind.TROUBLE }.map { it.text }
        // The same number in either grouping stands; a different one is named whole.
        assertEquals(emptyList(), wrong("The flat costs 1250000 rupees.", "The flat costs ₹12,50,000 [E1].")); assertEquals(emptyList(), wrong("The flat costs ₹12,50,000.", "The flat costs 1,250,000 rupees [E1]."))
        assertEquals(listOf("12,50,000 does not stand in E1"), wrong("The flat costs ₹12,60,000.", "The flat costs ₹12,50,000 [E1]."))
        assertEquals(listOf("1,250.75 does not stand in E1"), wrong("The desk costs $1,250.50.", "The desk costs $1,250.75 [E1]."))
        // Two readings: neither right nor wrong, unless the source writes the very same.
        for (t in listOf("€12,50", "€1.200")) { val r = said("The ticket costs 1250 or 1200 euros.", "The ticket costs $t [E1].")
            assertTrue(r.none { it.kind == Remark.Kind.TROUBLE } && r.any { it.kind == Remark.Kind.OPEN && "two ways" in it.text }, "$t -> $r")
            assertTrue(said("The ticket costs $t today.", "The ticket costs $t [E1].").none { "two ways" in it.text || it.kind == Remark.Kind.TROUBLE }, t) }
        // A plain decimal with three places is a decimal.
        assertEquals(emptyList(), wrong("Pi is about 3.142 here.", "Pi is about 3.142 [E1]."))
    }

    @Test fun folioChecksWhatItCanWithoutAModel() {
        val a = answer(); fun said(i: Int, b: Answer = a) = Check.of(b, b.sections[i])
        assertTrue(said(1).any { it.kind == Remark.Kind.FOUND && it.text == "14 is 72 − 58" }, said(1).toString())
        assertTrue(said(2).none { it.kind == Remark.Kind.TROUBLE }, said(2).toString())
        assertTrue(said(3).any { it.kind == Remark.Kind.FOUND && "word for word" in it.text }, said(3).toString())
        assertTrue(said(8).any { it.kind == Remark.Kind.FOUND && "Folio gets the same" in it.text }, said(8).toString())
        fun one(t: String) = answer(t).let { Check.of(it, it.sections[0]) }
        assertEquals("72% − 58% is 14 percentage points, not 14%", one("Retrieval practice improved recall by 14% [E1].").single { it.kind == Remark.Kind.TROUBLE }.text)
        assertTrue(one("It helped 83% of people [E1].").any { it.text == "83% does not stand in E1" })
        assertTrue(one("As [E9] shows, it always works.").any { "E9" in it.text && it.kind == Remark.Kind.TROUBLE })
        assertTrue(one("The study says \"it works for everyone\" [E1].").any { "does not stand in E1" in it.text })
        assertTrue(one("Calc: 72 - 58 = 15").any { it.text == "Folio gets 14, not 15" }, one("Calc: 72 - 58 = 15").toString()); assertTrue(one("Calc: 7 * 8 = 56").all { it.kind == Remark.Kind.FOUND }, one("Calc: 7 * 8 = 56").toString())
        assertTrue(one("Calc: f(x) = 3").single().kind == Remark.Kind.OPEN)
        // Nothing false gets a tick, and nothing right is called wrong.
        fun kinds(t: String) = one(t).map { it.kind }
        fun good(t: String) = assertTrue(kinds(t).all { it == Remark.Kind.FOUND } && one(t).isNotEmpty(), "$t -> ${one(t)}")
        fun bad(t: String) = assertTrue(Remark.Kind.TROUBLE in kinds(t), "$t -> ${one(t)}")
        good("Calc: 18 / 72 = 25%"); bad("Calc: 1 / 4 = 0.25%"); bad("Calc: (120 - 80) / 120 = 40 / 80 = 50%"); good("Calc: 40 / 80 = 1 / 2 = 50%"); bad("Calc: 17 / 5 = 3.00"); good("Calc: 10 / 3 = 3.33"); good("Calc: 10 / 3 ≈ 3.3"); bad("Calc: 1.6 km + 1.6 km = 3.2 m"); good("Calc: 1.6 km + 1.6 km = 3.2 km"); bad("Calc: 72% - 58% = 14%"); good("Calc: 72% - 58% = 14 percentage points"); good("Calc: 100% - 28% = 72%"); good("Calc: 100 % − 28 % = 72 %"); bad("Calc: 100% - 28% = 62%"); bad("Calc: 72% - 58% = 15 points")
        val tricky = listOf(Source("E1", "An insignificant difference was seen in 35% of 1,200 patients in 2019, against 3.5 in 95.", "X", "x"), Source("E2", "Nothing else.", "Y", "y"))
        fun about(t: String, also: String = "") = Answer("answer-0001", "Q", doc = "n", sources = tricky, about = also).reading(t, true).let { Check.of(it, it.sections[0]) }
        for (t in listOf("It found a \"significant difference\" [E1].", "It was \"5% of 1,200 patients\" [E1].", "There were \"200 patients\" [E1].", "It was 60 people in the end [E1].", "It was 1924 then [E1].", "It rose by 37% [E1].")) assertTrue(about(t).any { it.kind == Remark.Kind.TROUBLE } && about(t).none { it.kind == Remark.Kind.FOUND }, "$t -> ${about(t)}")
        assertTrue(about("My words say \"only in my selection\" [E2].", "only in my selection").any { it.kind == Remark.Kind.TROUBLE }, "What I selected is not what E2 says")
        val many = Source("E1", (1..4000).joinToString(" ") { "${it * 7}.${it % 10}%" }, "Big", "b"); val start = System.nanoTime(); Answer("answer-0001", "Q", doc = "n", sources = listOf(many)).reading((1..200).joinToString("\n\n") { "The value was ${it * 13 + 0.31} in group $it [E1]." }, true).let { a -> val g = Check.ground(a); a.sections.forEach { Check.of(a, it, g) } }; assertTrue(System.nanoTime() - start < 2_500_000_000, "It is quick enough to draw")
        assertTrue(one("Retrieval practice probably helps most people who try it in ordinary lessons for a while.").any { it.text == "Names no source" })
        assertTrue(one("Two studies with 3 groups are described here [E1].").isEmpty())
        assertTrue(one("At 24 hours 40 people took part [E1].").none { it.kind == Remark.Kind.TROUBLE })
    }

    @Test fun aLaterReplyNeverReplacesWhatAPersonReadOrWrote() {
        var a = answer(); a = a.propose("s2", Reader.read("It helped for a day [E1].").blocks, "Simpler", 5)
        assertEquals(0, a["s2"]!!.shown); assertEquals(1, a["s2"]!!.waiting); assertTrue("14" in a["s2"]!!.words)
        a = a.edit("s2", "My own words about it.", 6); assertEquals(By.PERSON, a["s2"]!!.now.by); assertNull(a["s2"]!!.waiting); assertEquals(2, a["s2"]!!.versions.size)
        a = a.propose("s2", Reader.read("Another try.").blocks, "Again", 7); assertEquals("My own words about it.", a["s2"]!!.words)
        a = a.choose("s2", 0); assertTrue("14" in a["s2"]!!.words); a = a.choose("s2", 1); a = a.dismiss("s2"); assertEquals(2, a["s2"]!!.versions.size)
        assertEquals(a, a.edit("s2", "My own words about it.", 9)); a = a.remove("s3"); assertFalse(a.shown.any { it.id == "s3" }); a = a.restore("s3"); assertTrue(a.shown.any { it.id == "s3" })
        assertEquals(a.shown.size, a.under("s1").size)
    }

    @Test fun aBrokenReplyGoesOnWhereItBroke() {
        var a = answer(reply.take(reply.indexOf("Children")), false).edit("s2", "Mine.", 3); val n = a.sections.size; val first = a.next; val cut = a.sections.last()
        // While the rest comes in the broken end can still be read, and a change made meanwhile stays.
        a = a.resumed("- A n", false, 4, first); assertTrue(a.shown.any { it.id == cut.id && it.cut }); a = a.edit("s1", "# My heading", 5)
        a = a.resumed("- A new end.\n\nAnd more.", true, 4, first, "Another model"); assertEquals("My heading", a["s1"]!!.words); assertTrue(a[cut.id]!!.removed && a.restore(cut.id).shown.any { it.id == cut.id })
        assertEquals("*AI · Stand-in and Another model*", a.markdown(listOf("s3", "s$first")).lines().last())
        assertEquals("Mine.", a["s2"]!!.words); assertEquals(n + 2, a.sections.size); assertEquals(a.sections.size, a.sections.map { it.id }.toSet().size); assertTrue(a.sections.none { it.cut })
    }

    @Test fun whatIsKeptNamesItsSourcesAndWhoWroteIt() {
        val a = answer(); val md = a.markdown(listOf("s2", "s3")); assertTrue("[Sample A 2026, p. 3](folio://excerpt/x1)" in md, md); assertTrue(md.endsWith("*AI · Stand-in*"))
        assertTrue("| Group | 24 hours | 7 days |\n| --- | --- | --- |" in md); assertEquals("(source not known)", answer("[E9]").markdown(listOf("s1"), false))
        val mine = a.edit("s2", "Only mine.", 2).markdown(listOf("s2")); assertEquals("Only mine.", mine)
        val plain = a.plain(listOf("s2", "s5", "s4")); assertTrue("(Sample A 2026, p. 3)" in plain && "**" !in plain && "(72 − 58)/100" in plain, plain)
        assertEquals(setOf("E2"), a.changed { if (it == "a") "h1" else "new" })
    }

    private fun room() = Files.createTempDirectory("answers").toFile()
    @Test fun openingAgainCostsNothingAndOldAnswersGo() {
        val dir = room(); val shelf = Shelf(dir, most = 3); val k = Shelf.key("vault", "q", "h1"); val a = answer().copy(key = k)
        shelf.save(a); assertEquals(a, Shelf(dir).same(k)); assertNull(shelf.same(Shelf.key("vault", "q", "h2"))); assertNotEquals(Shelf.key("a", "bc"), Shelf.key("ab", "c"))
        shelf.save(a.copy(id = "answer-0002", finish = Finish.STOPPED, key = "kk")); assertNull(shelf.same("kk"), "A broken answer is not taken for a whole one")
        File(dir, "answer-0009.answer").writeText("{broken"); assertNull(shelf.get("answer-0009")); assertEquals(2, shelf.all().size)
        for (i in 3..6) { shelf.save(a.copy(id = "answer-000$i")); File(dir, "answer-000$i.answer").setLastModified(1_000_000L * i + System.currentTimeMillis()) }
        assertTrue(shelf.count <= 3 + 1); shelf.without("b"); assertTrue(shelf.all().isEmpty()); shelf.clear(); assertEquals(0, shelf.count)
    }

    @Test fun twoRequestsCannotBothUseTheLastOfTheAllowance() {
        val file = File(room(), "purse.json"); val purse = Purse(file); purse.setLimits(Purse.nano(0.10), Purse.nano(0.15)); val most = Purse.nano(0.09)
        val go = CountDownLatch(1); val won = java.util.concurrent.atomic.AtomicInteger(); val lost = java.util.concurrent.atomic.AtomicInteger()
        (1..8).map { i -> thread { go.await(); try { purse.reserve("r$i", "OpenRouter", "m", most); won.incrementAndGet() } catch (_: OverLimit) { lost.incrementAndGet() } } }.also { go.countDown() }.forEach { it.join() }
        assertEquals(1, won.get()); assertEquals(7, lost.get()); assertEquals(most, Purse(file).spent())
        val id = purse.entries().single().id; purse.done(id, Purse.nano(0.01), 100, 50, 900); assertEquals(Purse.nano(0.01), purse.spent()); purse.reserve("next", "OpenRouter", "m", most)
        purse.unknown("next", 10); assertEquals(Purse.nano(0.10), purse.spent(), "It may have been charged"); assertFailsWith<OverLimit> { purse.reserve("next", "OpenRouter", "m", 1) }
        purse.free("next"); assertEquals(Purse.nano(0.01), purse.spent()); purse.clear(); assertEquals(Purse.nano(0.01), purse.spent(), "Clearing is no way past the limit")
        assertFailsWith<OverLimit> { purse.reserve("big", "OpenRouter", "m", Purse.nano(0.11)) }; assertFalse("Does it help" in file.readText())
    }
    @Test fun anUnknownPriceIsNotSentUntilThePersonAllowsIt() {
        val purse = Purse(File(room(), "p.json")); assertTrue("cannot say" in assertFailsWith<OverLimit> { purse.reserve("a", "Claude key", "m", null) }.message!!)
        purse.allow("Claude key", true); purse.reserve("a", "Claude key", "m", null); purse.reserve("b", "ChatGPT plan", "m", null, plan = true); purse.setLimits(0, 0); purse.reserve("c", "OpenRouter", "free", 0); assertFailsWith<OverLimit> { purse.reserve("d", "OpenRouter", "m", 1) }
        assertNull(Price("x", "0").most(10, 10)); assertTrue(Price("0", "0").free); assertEquals(0L, Price("0", "0").most(90_000, 4000, 1)); assertEquals(Purse.nano(0.0000005 * 1000 + 0.0000025 * 2000), Price("0.0000005", "0.0000025").most(1000, 2000))
        // A month with very many requests is still counted whole: older entries go, what this month cost does not.
        val at = room(); val busy = Purse(File(at, "busy.json")); busy.setLimits(100, 100); busy.reserve("paid", "Claude key", "m", 90); busy.again("Claude key", "m")
        val f = File(at, "many.json"); val book = kotlinx.serialization.json.Json.parseToJsonElement(File(at, "busy.json").readText()) as kotlinx.serialization.json.JsonObject; val (paid, free) = book["entries"] as kotlinx.serialization.json.JsonArray
        f.writeText(kotlinx.serialization.json.JsonObject(book + ("entries" to kotlinx.serialization.json.JsonArray(listOf(paid) + List(2100) { free }))).toString()); val many = Purse(f); many.again("Claude key", "m"); assertEquals(90, many.spent()); assertTrue("is left" in assertFailsWith<OverLimit> { many.reserve("next", "Claude key", "m", 20) }.message!!)
        val broken = File(room(), "b.json").apply { writeText("{") }; assertFailsWith<OverLimit> { Purse(broken).reserve("a", "r", "m", 1) }; assertEquals("$0.02", Purse.dollars(Purse.nano(0.011)))
    }

    @Test fun aQuestionIsAnsweredFromTheLibraryWithoutAModel() {
        val paper = Doc(id = "paper", title = "Recall", kind = Kind.PDF, pages = 1, pdfHash = "a".repeat(64), pageText = listOf(e1.text), source = Doc().source.copy(author = "Sample A", date = "2026"))
        val own = Doc(id = "own", title = "Diary", kind = Kind.DRAFT, text = "Retrieval practice helped me recall the list."); val from = Doc(id = "note", title = "Question")
        val a = Local.answer(inquire("Does retrieval practice help recall?", listOf(paper, own, from), false), from, "h", { "head-$it" }, at = 1)
        assertEquals(listOf(Part.HEADING, Part.QUOTE, Part.HEADING, Part.QUOTE, Part.CAUTION), a.sections.map { it.now.blocks[0].part }); assertTrue(a.sections.all { it.now.by == By.FOLIO })
        assertTrue("72%" in a.sections[1].words && "[E1]" in a.sections[1].words, a.sections[1].words); assertEquals("On this device", a.route); assertTrue("for you to judge" in a.sections.last().words, a.sections.last().words)
        assertTrue("p. 1](folio://doc/paper)" in a.markdown(listOf("s2")), a.markdown(listOf("s2"))); assertFalse("*AI ·" in a.markdown(listOf("s2")), "No model wrote this"); assertEquals(emptySet(), a.changed { "head-$it" })
        val none = Local.answer(inquire("What do penguins eat?", listOf(paper, own), false), from, "h", { "" }); assertEquals(1, none.sections.size); assertTrue("penguin" in none.sections[0].words, none.sections[0].words)
    }

    @Test fun whatLeavesIsOnlyWhatIsShown() {
        val secret = e1.copy(text = e1.text + " See folio://doc/private-marker", place = "PLACE-MARKER", doc = "DOC-MARKER", head = "HEAD-MARKER", passage = "PASSAGE-MARKER")
        val p = Prompt.ask("Does it help?", Depth.INTUITION, listOf(secret), true)
        assertTrue("[E1] After 24 hours" in p.shown && "comparison" in p.shown && "picture" in p.shown); for (m in listOf("MARKER", "folio://")) assertFalse(m in p.shown, m)
        val a = answer(); val again = Prompt.again(a, a["s2"]!!, Rework.SIMPLER); assertTrue("[E1]" in again.material && "seven days" !in again.material, "Only the source it names"); assertTrue("14 percentage points" in again.material)
        val on = Prompt.onward(answer(reply.take(400), false)); assertTrue("broke off" in on.question); assertTrue("speaks against" in Prompt.against(a).question)
        assertNotEquals(a.tag(listOf("s2")), a.edit("s2", "Other.", 1).tag(listOf("s2"))); assertTrue(folio.research.ownTag(a.tag(listOf("s2"))))
    }
    @Test fun aDiagramHasRowsAlsoWithACycle() {
        val b = Reader.read("```diagram\nA -> B\nB -> C\nA -> C: directly\nC -> A\nD -> C\n```").blocks.single(); val l = Layers(b)
        assertEquals(listOf("A", "D"), l.rows[0].map { l.names[it] }.sorted()); assertEquals(listOf("C"), l.rows.last().map { l.names[it] }); assertEquals(4, l.rows.flatten().toSet().size); assertEquals(5, l.arrows.size)
    }

    @Test fun whatThePersonSelectedIsNotPassedOffAsASource() {
        val mine = Source("E1", "does retrieval practice help", "My page", "note", own = true); val a = Answer("answer-0001", "Explain", doc = "note", sources = listOf(mine), about = mine.text).reading("It helped 72% of people [E1]. And more.", true)
        assertFalse(a.grounded); assertTrue(Check.of(a, a.sections[0]).isEmpty(), "There is nothing to compare it with"); assertEquals("It helped 72% of people. And more.", a.markdown(listOf("s1"), false)); assertEquals("It helped 72% of people. And more.", a.plain(listOf("s1")))
        assertEquals("Explain: does retrieval practice help", a.title); assertEquals("What speaks against the claim", a.copy(question = "What speaks against the claim?").title)
    }

    @Test fun pagesFromTheInternetAreOnlyTheOnesTheServiceListed() {
        val found = Web.sources(listOf(Page("https://www.nature.com/articles/x1?utm_source=a", "Sleep and memory", "Participants recalled 72% of items."), Page("https://nature.com/articles/x1/", "The same again"), Page("http://plain.example/a", "Not safe"), Page("https://user:pw@evil.example/", "Not safe"), Page("https://b.example/p", "  ")), 2, "20 Dec 2026")
        assertEquals(listOf("E2", "E3"), found.map { it.alias }); assertEquals("b.example · b.example", found[1].place)
        val t = Web.cite("It helps [nature.com](https://nature.com/articles/x1). See [the study](https://www.nature.com/articles/x1/#top), https://b.example/p, and [this](https://evil.example/steal?q=1).", found)
        assertEquals("It helps [E2]. See the study [E2], [E3], and this (not among the pages found).", t)
        val a = Answer("answer-0001", "Q", doc = "n", sources = found).reading(t, true); val md = a.markdown(listOf("s1"), false); assertTrue("[Sleep and memory · nature.com](https://www.nature.com/articles/x1?utm_source=a), found 20 Dec 2026" in md, md); assertFalse("evil.example" in md)
        val b = Answer("answer-0001", "Q", doc = "n", sources = found).reading("It was 83% in the end [E2].", true); assertEquals(Remark.Kind.OPEN, Check.of(b, b.sections[0]).single().kind, "Only a part of the page came along")
    }
    @Test fun whatWasLeftOutStaysOutUntilItIsBroughtBackAndDisagreementIsSaid() {
        fun paper(id: String, author: String, text: String) = Doc(id = id, title = id, kind = Kind.PDF, pages = 1, pdfHash = id.padEnd(64, 'a').take(64), pageText = listOf(text), source = Doc().source.copy(author = author, date = "2026"))
        val a = paper("a", "Sample A", "After 24 hours, 40 participants recalled 72% of items with retrieval practice and 58% with rereading."); val b = paper("b", "Sample B", "After 24 hours, 40 participants recalled 50% of items with retrieval practice and 61% with rereading."); val from = Doc(id = "n", title = "Q", project = "P")
        val i = inquire("Does retrieval practice beat rereading after 24 hours?", listOf(a, b), false); val all = Local.answer(i, from, "h", { "x" }); assertTrue(all.sections.any { "These disagree" in it.words }, all.sections.joinToString("\n") { it.words })
        val out = LeftOut(File(room(), "left.json")); val one = all.sources.first { it.doc == "b" }; out.add("P", one, 1); out.add("P", one, 2); assertEquals(1, out.all("P").size); assertTrue(out.keys("Other").isEmpty())
        val less = Local.answer(i, from, "h", { "x" }, out.keys("P")); assertTrue(less.sources.none { it.doc == "b" }); assertTrue("left out" in less.sections.last().words); assertTrue(less.sections.none { "These disagree" in it.words })
        out.back("P", one.key); assertTrue(Local.answer(i, from, "h", { "x" }, out.keys("P")).sources.any { it.doc == "b" })
    }

    @Test fun theSearchServiceListsItsPagesApartFromTheWords() {
        val lines = listOf("""{"choices":[{"delta":{"content":"It helps [nature.com](https://www.nature.com/a)."}}]}""", """{"choices":[{"delta":{"annotations":[{"type":"url_citation","url_citation":{"url":"https://www.nature.com/a","title":"Sleep","content":"It helps."}},{"url_citation":{"url":"javascript:x"}}]},"finish_reason":"stop"}]}""", """{"choices":[],"usage":{"prompt_tokens":10,"completion_tokens":5,"cost":0.0123}}""", "[DONE]").flatMap { listOf("data: $it", "") }
        val pages = ArrayList<Page>(); val text = StringBuilder(); val u = folio.assistant.Assistant.parse(folio.assistant.Provider.ROUTER, lines.asSequence(), { pages += it }) { text.append(it) }
        assertEquals(0.0123, u.cost); assertEquals("https://www.nature.com/a", pages.single().url); assertEquals("It helps [E1].", Web.cite(text.toString(), Web.sources(pages, 1, "today")))
    }

    @Test fun nothingThatWasWrittenIsLost() {
        fun words(t: String) = Reader.read(t).blocks.joinToString("\n") { it.words }
        assertEquals("If n<m and k>2 then stop.", words("If n<m and k>2 then stop.")); assertEquals("Use `List<String>` here.", words("Use `List<String>` here.")); assertEquals("So ${'$'}a<b${'$'} and ${'$'}c>d${'$'} hold.", words("So ${'$'}a<b${'$'} and ${'$'}c>d${'$'} hold.")); assertEquals("A bold word", words("A <b>bold</b> <span class=\"x\">word</span>"))
        val long = Reader.read((1..75).joinToString("\n") { "- item $it" }).blocks.single(); assertEquals(60, long.items.size); assertEquals(15, long.more); val table = Reader.read("|a|b|\n|-|-|\n" + (1..70).joinToString("\n") { "|$it|x|" }).blocks.single(); assertEquals(60, table.rows.size - 1); assertEquals(10, table.more)
        val huge = answer((1..400).joinToString("\n\n") { "Paragraph $it." }); assertTrue("longer than Folio keeps" in huge.sections.last().words && huge.sections.last().now.by == By.FOLIO)
        // A person's own wording keeps all of it, their links too.
        val mine = "See [my page](https://example.org/a) and [that note](folio://doc/mine) where n<b>k.\n\n" + (1..90).joinToString("\n") { "- my item $it" }; val a = answer().edit("s2", mine, 3); assertTrue("https://example.org/a" in a.markdown(listOf("s2")) && "folio://doc/mine" in a.markdown(listOf("s2")) && "n<b>k" in a.markdown(listOf("s2")) && "my item 90" in a.markdown(listOf("s2")))
    }
    @Test fun editingWithoutAChangeChangesNothing() {
        val a = answer(reply + "\n\nExample: Ten cards.\n\nQuestion: Why?\n\n### Smaller\n\n[see](folio://doc/secret) it.\n\n```kotlin\nval x = List<Int>()\n```\n\n> A quotation\n> over two lines")
        for (s in a.sections) { assertEquals(a, a.edit(s.id, a.source(s.id), 9), "${s.now.blocks[0].part}: ${a.source(s.id)}"); assertEquals(s.now.blocks, Reader.read(a.source(s.id)).blocks, a.source(s.id)) }
        val linked = a.sections.first { it.words.startsWith("see it") }; val fixed = a.edit(linked.id, a.source(linked.id).replace("it.", "it!"), 9); assertFalse("folio://doc/secret" in fixed.markdown(listOf(linked.id)), "A model's link does not survive a person's correction")
        val twins = Reader.read("```diagram\na[Same] --> b[Same]\n```").blocks.single(); assertEquals(2, twins.items.map { it.text }.toSet().size); assertEquals(1, Layers(twins).arrows.size); assertEquals(3, Reader.read("```chart\nlabels: x, x\nA: 1, 2\nA: 3, 4\n```").blocks.single().rows.map { it[0] }.toSet().size)
    }
    @Test fun anAnswerKnowsEverythingItWasMadeFrom() {
        val a = answer().copy(from = listOf("beside", "said-before")); assertEquals(setOf("note", "beside", "said-before", "a", "b"), a.grounds)
        val shelf = Shelf(room()); shelf.save(a); shelf.prune { it != "beside" }; assertEquals(0, shelf.count); shelf.save(a); shelf.prune { true }; assertEquals(1, shelf.count)
        val purse = Purse(File(room(), "p.json")); purse.setLimits(100, 100); purse.allow("X", true); purse.reserve("a", "X", "m", 100); assertTrue("used up" in assertFailsWith<OverLimit> { purse.reserve("b", "X", "m", null) }.message!!)
        val blocked = File(room(), "file").apply { writeText("") }; assertTrue("cannot be written" in assertFailsWith<OverLimit> { Purse(File(blocked, "p.json")).reserve("a", "X", "m", 1) }.message!!); assertFalse(Purse(File(room(), "b.json").apply { writeText("{") }).allows("X"))
        val list = File(room(), "prices.json"); val before = folio.assistant.Assistant.prices; list.writeText("""{"m":{"input":"0.000002","output":"0.00001"}}"""); folio.assistant.Assistant.keepPrices(list); assertEquals("0.000002", folio.assistant.Assistant.prices["m"]?.input); folio.assistant.Assistant.keepPrices(File(room(), "none")); assertTrue(folio.assistant.Assistant.prices.isEmpty() || before.isNotEmpty())
    }

    @Test fun aSumIsNeverCalledRightOrWrongForAPartOfWhatIsWritten() {
        fun kind(t: String) = Check.sum(t)?.kind
        for (t in listOf("1 / 2 = .5", "3² + 4² = 5²", "37 × 33 = 1.2 × 10³", "3.5 m × 3.4 m = 11.9 m²", "0.02 + 0.03 = .05")) assertEquals(Remark.Kind.FOUND, kind(t), "$t -> ${Check.sum(t)}")
        for (t in listOf("10 / 2 = .5", "2 + 3 = 5²", "37 × 33 = 1.3 × 10³", "1 + 1 = 2 × 10²")) assertEquals(Remark.Kind.TROUBLE, kind(t), "$t -> ${Check.sum(t)}")
        // Dots where a number should be are not a number, and never stop the answer from being shown.
        for (t in listOf("30% − 25% = ... points", "30% − 25% = , pp", "2 + 2 = ...")) assertEquals(Remark.Kind.OPEN, kind(t), t)
        // The fraction as it is drawn and the line it is checked as say the same.
        for (t in listOf("\\frac{3}{4} \\div \\frac{1}{2} = 1.5", "\\frac{2}{3}^2 = \\frac{4}{9}", "2 \\times \\frac{3}{4} = 1.5")) assertEquals(Remark.Kind.FOUND, kind(Tex.plain(t)), "$t -> ${Tex.plain(t)} ${Check.sum(Tex.plain(t))}")
        assertEquals(Remark.Kind.TROUBLE, kind(Tex.plain("\\frac{3}{4} \\div \\frac{1}{2} = 0.375")))
        assertEquals(Remark.Kind.OPEN, kind(Tex.plain("2\\frac{1}{2} = 2.5")), Tex.plain("2\\frac{1}{2} = 2.5"))
    }

    @Test fun formulasKeepTheirMeaningOnOneLine() {
        fun p(t: String) = Tex.plain(t)
        assertEquals("(1/2)mv²", p("\\frac{1}{2}mv^2")); assertEquals("1/2x", p("\\frac{1}{2x}")); assertEquals("(1/2)x", p("\\frac12 x"))
        assertEquals("(2/3)", p("\\left(\\frac23\\right)")); assertEquals("a/b + c", p("\\frac{a}{b} + c")); assertEquals("2 1/2", p("2\\frac{1}{2}"))
        assertEquals("A ⇌ B", p("A \\rightleftharpoons B")); assertEquals("(a ⇀ b)", p("\\left(a \\rightharpoonup b\\right)"))
        assertTrue("\\righttail" in p("a \\righttail b"), "a command it does not know is shown by its name")
        val grid = p("\\begin{pmatrix} 1 & 2 \\\\[4pt] 3 & 4 \\end{pmatrix}"); assertTrue("4pt" !in grid && "3" in grid, grid)
        assertTrue(p("\\begin{Bmatrix} 1 \\end{Bmatrix}").let { it.startsWith("{") && it.endsWith("}") }); assertTrue("‖" in p("\\begin{Vmatrix} 1 \\end{Vmatrix}"))
        assertTrue("*" !in p("\\operatorname*{argmax}_x f"), p("\\operatorname*{argmax}_x f"))
    }

    @Test fun aPageWithBracketsInItsAddressIsStillASource() {
        val found = Web.sources(listOf(Page("https://en.wikipedia.org/wiki/Mercury_(planet)", "Mercury")), 1, "")
        assertEquals("https://en.wikipedia.org/wiki/Mercury_%28planet%29", found.single().url)
        for (t in listOf("See [Mercury](https://en.wikipedia.org/wiki/Mercury_(planet)).", "See [Mercury](https://en.wikipedia.org/wiki/Mercury_%28planet%29).")) assertEquals("See Mercury [E1].", Web.cite(t, found))
        assertEquals("See [E1].", Web.cite("See https://en.wikipedia.org/wiki/Mercury_(planet).", found))
        assertEquals("(see [E1])", Web.cite("(see https://en.wikipedia.org/wiki/Mercury_(planet))", found))
        assertEquals(found.single().url, Web.safe(found.single().url), "read again from the note, it is the same address")
    }

    @Test fun aHostileLineDoesNotHoldUpTheFigures() {
        val line = "a: " + "1/1 ".repeat(2500) + ",".repeat(9000)
        val from = System.nanoTime(); Live.found(line); assertTrue(System.nanoTime() - from < 2_000_000_000L)
        assertTrue("belongs to “a”" in Attention.read(listOf("size: 4", "scores: 3, 2", "words: a, b")).drawn.spoken)
        assertTrue("belong to “a” and “b”" in Attention.read(listOf("size: 4", "scores: 3, 3, 1", "words: a, b, c")).drawn.spoken)
    }
}
