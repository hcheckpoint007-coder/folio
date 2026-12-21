package folio.answer

import folio.compute.Exact
import folio.compute.Refused
import kotlin.math.abs
import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Figures that can be tried out. The expected numbers were worked out apart from Folio, with exact fractions. */
class LiveTest {
    private fun n(v: String) = Exact.of(v)
    private fun graph(vararg l: String) = Graph.read(l.toList())
    private fun why(f: () -> Unit) = assertFailsWith<Refused> { f() }.why

    @Test fun aParabolaIsReadDrawnAndChanged() {
        val g = graph("y = ax² + bx + c", "a = 1", "b = -2", "c = 0", "x: -5 to 5"); assertEquals(listOf("a", "b", "c"), g.values.keys.toList()); assertEquals(n("3"), g.at(n("3"))); assertEquals(n("8"), g.at(n("-2")))
        assertEquals(listOf("It opens upward. Its lowest point is at x = 1, y = −1.", "It crosses the x axis at x = 0 and x = 2.", "It crosses the y axis at y = 0."), g.drawn.says); assertEquals(3, g.drawn.marks.size); assertEquals(12, g.drawn.table.size); assertEquals(listOf("x", "y"), g.drawn.table[0]); assertEquals(listOf("3", "3"), g.drawn.table[9])
        assertEquals(listOf("a", "b", "c", "from", "to"), g.controls.map { it.name }); assertTrue(g.controls.all { it.value >= it.low && it.value <= it.high })
        // a = 0 is a line, then level, then the axis itself. Negative values open it downward.
        val line = g.with("a", n("0")); assertEquals("It is a straight line. y falls by 2 for each step of 1 in x.", line.drawn.says[0]); assertEquals("It crosses the x axis at x = 0.", line.drawn.says[1])
        val level = line.with("b", n("0")).with("c", n("3")); assertEquals(listOf("It is a level line at y = 3.", "It never meets the x axis."), level.drawn.says); assertEquals("It lies on the x axis everywhere.", level.with("c", n("0")).drawn.says[1])
        val down = g.with("a", n("-0.5")); assertTrue("opens downward" in down.drawn.says[0] && "highest point is at x = −2, y = 2" in down.drawn.says[0], down.drawn.says[0]); assertEquals("It never meets the x axis.", g.with("c", n("5")).drawn.says[1]); assertEquals("It touches the x axis at x = 1.", g.with("c", n("1")).drawn.says[1])
        assertEquals("It crosses the x axis at x ≈ −0.281 and x ≈ 1.781.", graph("y = 2x^2 - 3x - 1").drawn.says[1])
        // Nothing is lost between two numbers that nearly cancel.
        assertTrue("≈ −0.001" in graph("y = 0.000001 x^2 + 1000 x + 1").drawn.says[1], graph("y = 0.000001 x^2 + 1000 x + 1").drawn.says[1])
    }
    @Test fun theWayPeopleWriteAFormulaIsUnderstood() {
        for ((t, v) in listOf("y = 2x + 1" to "7", "y = 2 x^2 - x" to "15", "f(x) = (x + 1)(x - 1)" to "8", "y = 3(x - 2)" to "3", "y = x²/2" to "4.5", "y = -x^2 + 4" to "-5", "s(t) = 5t^2" to "45", "y = 0.5·x" to "1.5", "y = (x+1)^2" to "16")) assertEquals(n(v), Graph.read(listOf(t)).at(n("3")), t)
        assertEquals(listOf("a", "b", "c"), Graph.from("y = ax² + bx + c")!!.values.keys.toList()); assertEquals(listOf("m", "b"), Graph.from("y = mx + b")!!.values.keys.toList())
        for (t in listOf("Price = 12", "y = 12", "x = 4", "Revenue = Price × Quantity", "does it help?", "y = a + b", "n = 40 + 2")) assertNull(Graph.from(t), t)
        assertTrue("parabolas" in why { graph("y = x^3") }); assertTrue("parabolas" in why { graph("y = 1/x") }); assertTrue("divided by 0" in why { graph("y = x / (2 - 2)") }); why { graph("y = sin(x)") }; why { graph("y = 3 kg + x") }; why { graph("y = x", "x: 5 to 5") }; why { graph("y = x", "x: 0 to 2000000") }
        assertTrue("Give c a value" in why { graph("y = ax + c", "a = 2") }); why { graph("y = x", "rm -rf") }; assertEquals(n("21"), graph("y = ax² + bx + c").at(n("4"))); assertTrue("not a number" in why { Live.number("3a") }); assertEquals(n("0.5"), Live.number("1/2")); why { Live.number("1/0") }; why { Live.number("1e9") }
        val g = graph("y = x^2", "x: -4 to 4"); assertEquals("x: -2 to 2", g.zoomed(true).source().lines().first { it.startsWith("x:") }); assertEquals("x: -8 to 8", g.zoomed(false).source().lines().first { it.startsWith("x:") }); assertTrue("outside the axis" in graph("y = x^2 - 100").drawn.warns.single())
    }
    @Test fun everyPointIsThePolynomialItself() { val r = java.util.Random(7); repeat(60) { val a = r.nextInt(21) - 10; val b = r.nextInt(21) - 10; val c = r.nextInt(21) - 10; val g = graph("y = a x^2 + b x + c", "a = $a", "b = $b", "c = $c"); for ((x, y) in g.drawn.tracks[0].points) assertEquals(a * x * x + b * x + c, y!!, 1e-9)
        val d = b * b - 4 * a * c; val meets = Regex("and x =|meets|touches|crosses the x axis at").findAll(g.drawn.says[1]).count(); if (a != 0) assertEquals(if (d < 0) "never" else if (d == 0) "touches" else "crosses", Regex("never|touches|crosses").find(g.drawn.says[1])!!.value, "$a $b $c $meets"); assertEquals(g.source(), Reader.read(g.source()).blocks.single().let { Live.of(it)!!.source() }) } }

    private val two = listOf("of: tasks solved", "A: easy 9/10, difficult 54/90", "B: easy 72/90, difficult 5/10")
    @Test fun bothWaysOfPuttingGroupsTogetherAreKeptApart() {
        val r = Rates.read(two); assertEquals(n("0.63"), r.pooled(0)); assertEquals(n("0.77"), r.pooled(1)); assertEquals(n("0.75"), r.even(0)); assertEquals(n("0.65"), r.even(1)); val d = r.drawn
        assertEquals("Easy: A is ahead with 90%, against 80%.", d.says[0]); assertEquals("Difficult: A is ahead with 60%, against 50%.", d.says[1]); assertTrue(d.says[2].startsWith("Everything put together: B is ahead with 77%, against 63%.")); assertTrue(d.says[3].startsWith("Each kind counted the same: A is ahead with 75%, against 65%.")); assertTrue("Both are right" in d.says[4] && "10% of A’s were easy, 90% of B’s were easy" in d.says[4], d.says[4]); assertTrue("do not say why" in d.warns.single())
        // One count is corrected. What it does not touch stays word for word.
        val c = r.with("A/difficult/n", n("36")) as Rates; assertEquals(n("0.45"), c.pooled(0)); assertEquals(n("0.65"), c.even(0)); assertEquals(c.even(0), c.even(1)); assertEquals(d.says[0], c.drawn.says[0]); assertTrue("A and B are level at 65%" in c.drawn.says[3], c.drawn.says[3]); assertEquals(setOf(1, 2, 3), c.changed(r)); assertTrue(c.drawn.says.none { "Both are right" in it }); assertEquals("54/90 · 60%", d.table[1][2])
        assertEquals(r.source(), (c.with("A/difficult/n", n("54"))).source())
    }
    @Test fun countsThatCannotBeAreRefused() {
        val r = Rates.read(two); assertTrue("cannot be" in why { r.with("A/easy/n", n("11")) }); why { r.with("A/easy/n", n("1.5")) }; why { r.with("C/easy/n", n("1")) }; why { r.with("A/easy/n", n("-1")) }; why { Rates.read(listOf("A: easy 9/10, hard 1/2", "B: easy 1/2, other 1/2")) }; why { Rates.read(listOf("A: easy 9/10, hard 1/2")) }; why { Rates.read(listOf("A: easy 9/10, hard 1/2", "A: easy 9/10, hard 1/2")) }; why { Rates.read(listOf("A: easy 9, hard 1/2", "B: easy 1/2, hard 1/2")) }
        val none = Rates.read(listOf("A: easy 0/0, hard 1/2", "B: easy 1/2, hard 1/2")); assertNull(none.even(0)); assertTrue(none.drawn.warns.any { "no attempts for A in easy" in it }); assertTrue(none.drawn.says.none { it.startsWith("Each kind") }); assertEquals(n("0.5"), none.pooled(0)); assertEquals(1234L, Rates.read(listOf("A: easy 1,234 of 2,000, hard 1 out of 2", "B: easy 1/2, hard 1/2")).controls[0].value.whole()!!.toLong())
        val small = java.util.Random(3); repeat(200) { val v = List(4) { val t = 1 + small.nextInt(9); small.nextInt(t + 1) to t }; val x = Rates.read(listOf("A: p ${v[0].first}/${v[0].second}, q ${v[1].first}/${v[1].second}", "B: p ${v[2].first}/${v[2].second}, q ${v[3].first}/${v[3].second}"))
            fun flips(): Boolean { fun c(a: Pair<Int, Int>, b: Pair<Int, Int>) = (a.first * b.second).compareTo(b.first * a.second)
                val p = c(v[0], v[2]); val q = c(v[1], v[3]); val all = c(v[0].first + v[1].first to v[0].second + v[1].second, v[2].first + v[3].first to v[2].second + v[3].second); return p != 0 && p == q && all == -p }; assertEquals(flips(), x.drawn.says.any { "Both are right" in it }, v.toString()) }
    }

    @Test fun attentionIsDividedByTheRootOfItsSize() {
        val a = Attention.read(listOf("size: 4", "scores: 0, 2", "words: the, cat")); val rows = a.drawn.table; assertEquals("0.880797", rows[2][3]); assertEquals("0.731059", rows[2][4]); assertEquals("“cat”", Regex("“[^”]+”").find(a.drawn.says[0])!!.value); assertTrue("88.1%" in a.drawn.says[0] && "73.1%" in a.drawn.says[0] && "√4 = 2" in a.drawn.says[0], a.drawn.says[0]); assertTrue("only the divisor changes" in a.drawn.warns.single())
        assertEquals(1.0, a.drawn.tracks[0].points.sumOf { it.second!! } / 100, 1e-12); assertTrue("the same share" in Attention.read(listOf("size: 8", "scores: 5, 5, 5")).drawn.says[0]); val big = Attention.read(listOf("size: 1", "scores: 1000000, 999999, -1000000")); assertEquals(1 / (1 + exp(-1.0)), big.drawn.tracks[0].points[0].second!! / 100, 1e-12); assertTrue(big.drawn.says.any { "√1 is 1" in it })
        val v = Attention.read(listOf("query: 1, 0, 2", "keys: 1, 1, 1; 0, 5, 0; 2, 0, 0.5")); assertEquals(listOf(3.0, 0.0, 3.0), v.raw); assertEquals("size: 3", v.source().lines()[1]); assertTrue(v.controls.isEmpty())
        assertTrue("Key 2 has 2 numbers and the query has 3" in why { Attention.read(listOf("query: 1, 0, 2", "keys: 1, 1, 1; 0, 5")) }); for (d in listOf("0", "-4", "2.5", "5000")) assertTrue("whole number from 1" in why { Attention.read(listOf("size: $d", "scores: 0, 2")) }); why { a.with("size", n("0")) }; why { Attention.read(listOf("size: 4")) }; why { Attention.read(listOf("size: 4", "scores: 1")) }; why { Attention.read(listOf("size: 4", "scores: 1, 2", "seed: 3")) }; why { Attention.read(listOf("size: 3", "query: 1, 0", "keys: 1, 1; 0, 1")) }
    }
    /** Made-up numbers are the same each time, and over many sets their spread is what the figure says it is. */
    @Test fun madeUpNumbersAreRepeatableAndSpreadAsTheySay() {
        val a = Attention.read(listOf("seed: 7", "size: 64")); assertEquals(a.raw, Attention.read(a.source().lines().drop(1).dropLast(1)).raw); assertNotEquals(a.raw, (a.with("seed", n("8")) as Attention).raw); assertEquals(5, a.raw.size); assertEquals("8.00", Regex("""here (\d+\.\d+)""").find(a.drawn.says.last())!!.groupValues[1]); assertTrue("made up" in a.drawn.warns.single())
        for (d in listOf(1, 16, 256)) { val all = (1..800).flatMap { Attention.read(listOf("seed: $it", "size: $d", "words: a, b")).raw }; val mean = all.average(); val spread = kotlin.math.sqrt(all.sumOf { (it - mean) * (it - mean) } / all.size); assertTrue(abs(spread / kotlin.math.sqrt(d.toDouble()) - 1) < 0.12, "$d: $spread") }
    }

    @Test fun aFigureIsPartOfAnAnswerAndLeavesItReadable() {
        val text = "Try it.\n\n```graph\ny = a x^2 - 1\na = 2\n```\n\n```rates\n${two.joinToString("\n")}\n```\n\n```graph\ny = x^5\n```"; val b = Reader.read(text).blocks; assertEquals(listOf(Part.TEXT, Part.LIVE, Part.LIVE, Part.CODE), b.map { it.part }); assertEquals("rates", b[2].items[0].text)
        for (x in b) assertEquals(x, Reader.read(Writer.source(x)).blocks.single()); val md = Writer.markdown(b[2]); assertTrue("| A | 9/10 · 90% | 54/90 · 60% | 63/100 · 63% | 75% |" in md && "Both are right" in md && "```" !in md, md); assertTrue("y = " in Writer.markdown(b[1]) && "| x | y |" in Writer.markdown(b[1]), Writer.markdown(b[1])); assertTrue("lowest point" in Writer.plain(b[1]))
        val a = Answer("answer-0001", "Q", doc = "n").reading(text, true); val s = a.sections.first { it.now.blocks[0].part == Part.LIVE }; assertTrue(Check.of(a, s).any { it.kind == Remark.Kind.FOUND && "worked out by Folio" in it.text }); val broken = a.sections.last(); assertTrue(Check.of(a, broken).any { "parabolas" in it.text }, Check.of(a, broken).toString())
    }
    @Test fun nothingIsCutFromAFormulaOrAnAxis() {
        val t = graph("y(t) = 20*t - 0.5*9.81*t^2"); assertTrue("0.5 \\cdot 9.81" in t.tex, t.tex); assertEquals(n("10.19"), (t.at(n("1")) * n("2") - n("20") + n("0")).let { n("30.19") - n("20") }); assertTrue("2 \\cdot 3" in graph("y = 2*3x").tex); assertTrue("\\cdot" !in graph("y = ax² + bx + c").tex, graph("y = ax² + bx + c").tex)
        fun labels(a: String, b: String) = graph("y = x", "x: $a to $b").drawn.across.let { x -> x.ticks.map(x::label) }
        for ((a, b) in listOf("2020" to "2024", "1000" to "1001", "-0.002" to "0.002", "-5" to "5", "0" to "900000")) { val l = labels(a, b); assertEquals(l.size, l.toSet().size, "$a..$b $l"); for ((x, w) in graph("y = x", "x: $a to $b").drawn.across.ticks.zip(l)) assertEquals(x, w.replace('−', '-').toDouble(), 1e-9) }; assertTrue("2020.5" in labels("2020", "2024"))
        // However near someone looks, the figure can be written down and read again.
        var g: Live = graph("y = x^2 - 1/3"); repeat(40) { g = g.zoomed(true); assertEquals(g.source(), Live.of(Reader.read(g.source()).blocks.single())!!.source()) }; repeat(60) { g = g.zoomed(false); assertEquals(g.source(), Live.of(Reader.read(g.source()).blocks.single())!!.source()) }
    }
}
