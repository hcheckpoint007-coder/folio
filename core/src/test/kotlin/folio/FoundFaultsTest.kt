package folio

import folio.answer.Answer
import folio.answer.Block
import folio.answer.Item
import folio.answer.Part
import folio.answer.Reader
import folio.answer.Source
import folio.answer.Writer
import folio.assistant.Studio
import folio.compute.Algebra
import folio.compute.Formula
import folio.compute.Refused
import folio.compute.Written
import folio.correct.Links
import folio.research.ResearchTemplate
import folio.research.bibtex
import folio.research.portableMarkdown
import folio.research.recalled
import folio.research.sameWords
import folio.study.Question
import folio.study.TestMe
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** One test for each fault three readers found in 3.6.0 before it was released. Every one of them failed before its repair. */
class FoundFaultsTest {
    private fun plainly(s: String, vararg names: String) = Formula.read("y = $s", names.toSet()).term.plainly()

    // ---- Sums
    @Test fun aHalfInsideADecimalIsNotCounted() {
        assertFalse(Formula.readings(listOf("a = 2.4/2 kg"), emptySet()).any { "2.2" in it })
        assertTrue(Formula.readings(listOf("a = 1/2 kg"), emptySet()).any { "0.5 kg" in it })
    }
    @Test fun thePlainFormHasOneReading() {
        assertEquals("(−2)^2", plainly("(-2)^2")); assertEquals("−2^2", plainly("-2^2")); assertEquals("(2^3)^2", plainly("(2^3)^2")); assertEquals("2^3", plainly("2^3"))
    }
    @Test fun halfAPercentIsAskedAbout() {
        assertTrue("1/2 %" in assertFailsWith<Refused> { Formula.read("a = 1/2%") }.why); Formula.read("a = 1 ÷ (2%)"); Formula.read("a = 50% × 2")
    }
    @Test fun ownUnitsAreRaisedLikeAnyOther() { assertEquals(plainly("5 m²").replace("m", "tile"), plainly("5 tiles²")) }
    @Test fun aThirdIsWrittenAsAThird() {
        val e = assertIs<Written.Equation>(Algebra.read("3x = 1")); assertEquals("1/3", assertIs<Algebra.Solution.Values>(Algebra.solve(e.left, e.right)).x.single().toString())
        val p = assertIs<Written.Expression>(Algebra.read("x²/3 + x/4 − 2/3")).p; assertEquals("(1/3)x² + 0.25x − 2/3", p.written()); assertEquals(p, assertIs<Written.Expression>(Algebra.read(p.written())).p, "and it reads back the same")
        assertEquals("(x − 1/3)²", Algebra.factor(assertIs<Written.Expression>(Algebra.read("x² − 2x/3 + 1/9")).p)); assertEquals("(1/3)(x + 1)(x − 1)", Algebra.factor(assertIs<Written.Expression>(Algebra.read("x²/3 − 1/3")).p))
    }
    @Test fun twoSolutionsMayBeWrittenShort() {
        val q = Question(Question.Kind.WORKING, "Solve", "x = 2 or x = 3", hints = emptyList(), explain = "", equation = "x² − 5x + 6 = 0")
        for (l in listOf("x = 2 or 3", "x = 3 or x = 2")) assertIs<TestMe.Mark.Right>(TestMe.mark(q, l), l); for (l in listOf("x = 2 or 4", "x = 2 or y", "x = 2 or")) assertIs<TestMe.Mark.Wrong>(TestMe.mark(q, l), l)
    }
    @Test fun aTotalIsLinkedToTheNumbersOfItsOwnPlan() {
        val d = Doc(id = "n", text = "8 people: 8 copies at ₹8 each, code 8"); val uses = Links.of(Links.total(d)); val qs = folio.correct.Quantities.of(d.text)
        assertEquals(listOf(qs[1].key, qs[2].key), uses.map { it.from.key })
    }
    @Test fun theSameNumberWrittenAnotherWayIsRemembered() {
        assertFalse(recalled("1250 people and 0.5", "There were 1,250 people and 0.50 of them").any { "Does not stand there" in it || "You left out" in it })
        assertTrue(recalled("1260", "1,250 people").any { "Does not stand there" in it })
    }

    // ---- Answers
    private fun blocks(t: String) = Reader.read(t).blocks
    @Test fun nothingAfterAFormulaIsLost() { assertEquals(listOf(Part.EQUATION, Part.TEXT), blocks("$$\nx = 1\n$$ where x is a length.").map { it.part }); assertEquals("where x is a length.", blocks("\\[\nx = 1\n\\] where x is a length.").last().text) }
    @Test fun codeOnOneLineDoesNotSwallowTheRest() { val b = blocks("```x = 5```\n\nThen this."); assertEquals(listOf(Part.CODE, Part.TEXT), b.map { it.part }); assertEquals("x = 5", b[0].text); assertEquals("a = 1", blocks("```\na = 1\n```")[0].text)
        assertEquals(listOf(Part.TEXT), blocks("```a``` and ```b```").map { it.part }); val long = "```" + " ".repeat(20_000) + "`x"; val start = System.nanoTime(); blocks(long); assertTrue(System.nanoTime() - start < 5_000_000_000, "one line must not take seconds") }
    @Test fun codeWithAFenceInsideComesBackWhole() { for (t in listOf("```\ninner\n```", "a ```` b", "plain")) { val b = Block(Part.CODE, t, items = listOf(Item("text"))); assertEquals(t, Reader.read(Writer.markdown(b), true).blocks.single().text) } }
    @Test fun aLimitATipAndASharpKeepTheirMeaning() {
        blocks("Limits: only below 40 °C.").single().let { assertEquals(Part.CAUTION, it.part); assertEquals("**Limits.** only below 40 °C.", Writer.markdown(it)); assertEquals(it, blocks(Writer.source(it)).single()) }
        assertEquals("**Not settled.** Two sources differ.", Writer.markdown(blocks("Uncertain: Two sources differ.").single()))
        blocks("> [!TIP]\n> Use a ruler.").single().let { assertEquals(Part.TEXT, it.part); assertEquals("**Tip.** Use a ruler.", it.text) }; for (k in listOf("Warning", "Danger", "Error", "Important")) blocks("> [!${k.uppercase()}]\n> Hot.\n> Very.").single().let { assertEquals(Part.CAUTION, it.part); assertEquals("**$k.** Hot.\nVery.", Writer.markdown(it)); assertEquals(it, blocks(Writer.source(it)).single()) }
        assertEquals("Learning C#", blocks("## Learning C#").single().text); assertEquals("Results", blocks("## Results ##").single().text)
    }
    @Test fun wordsOnTwoLinesStayTwoWords() { assertEquals("one two", Reader.clean("one<br>two")); assertEquals("one two", Reader.clean("one <br/> two")); assertEquals("one two", Reader.clean("<p>one</p><p>two</p>"))
        for ((t, w) in listOf("10<br>.5" to "10 .5", "5<br>-3" to "5 -3", "$5<br>$6" to "$5 $6", "one<br>**two**" to "one **two**", "one<br><b>two</b>" to "one two", "one<br>, two" to "one, two", "one<br>\ntwo" to "one\ntwo", "`a<br>b`" to "`a<br>b`")) assertEquals(w, Reader.clean(t), t)
        assertEquals("bold", Reader.clean("<b>bo</b>ld")) }
    @Test fun aSentenceEndsAfterSecondsAndBeforeAPercentage() {
        for ((t, n) in listOf("It took 30 sec. 72% recalled it." to 2, "It took 1.5 sec. 12 words were recalled." to 2, "The answer was no. 72% recalled it." to 2, "See ch. 4 sec. 2 for more." to 1, "See vol. 3 no. 2 for more." to 1, "See Fig. 3 for more." to 1, "It was 72% vs. 58% after a day." to 1))
            assertEquals(n, folio.research.sentences(t).size, t)
    }
    @Test fun aChainOfArrowsIsSeveral() {
        val d = blocks("```mermaid\nflowchart LR\nA[Start] --> B --> C[End]\n```").single(); assertEquals(Part.DIAGRAM, d.part); assertEquals(listOf(listOf("Start", "B", ""), listOf("B", "End", "")), d.rows)
        for (l in listOf("A[Start] --> B[x -> y]", "A[Start] --> B[\"x -> y\"]")) assertEquals(listOf(listOf("Start", "x -> y", "")), blocks("```mermaid\nflowchart LR\n$l\n```").single().rows, l)
        assertEquals(listOf(listOf("A", "x -> y", ""), listOf("x -> y", "C", "")), blocks("```mermaid\nflowchart LR\nA --> B[x -> y] --> C\n```").single().rows)
        assertEquals(listOf(listOf("A", "B", "goes -> on")), blocks("```diagram\nA -> B: goes -> on\n```").single().rows)
    }
    @Test fun cellsWithoutAHeadAreKept() { val t = blocks("| a | b |\n|---|---|\n| 1 | 2 | 3 |\n| 4 | 5 |").single(); assertEquals(listOf(listOf("a", "b", ""), listOf("1", "2", "3"), listOf("4", "5", "")), t.rows) }
    @Test fun onlyTheBlankOfAMarkGoesWithIt() {
        val a = Answer("answer-0001", "Q", doc = "n", sources = listOf(Source("E1", "mine", "Mine", "n", own = true), Source("E2", "Said.", "A paper", "p"))).reading("Run `git add .` now [E1]. Pourquoi ? It holds [E2].", true); val ids = a.shown.map { it.id }
        assertTrue("Run `git add .` now. Pourquoi ? It holds " in a.markdown(ids), a.markdown(ids)); assertEquals("Run git add . now. Pourquoi ? It holds (A paper).", a.plain(ids).replace("`", ""))
        assertFalse("A paper" in a.unsourced() || "[" in a.unsourced(), "no name of a source goes along with a follow-up: ${a.unsourced()}")
    }

    // ---- Sources
    @Test fun aQuotationEndsWhereItsWordsEnd() {
        assertFalse(sameWords("effective", "It was ineffective.")); assertTrue(sameWords("effective", "Ineffective at first, then effective.")); assertFalse(sameWords("rose by 1", "It rose by 12%")); assertTrue(sameWords("学习", "机器学习很有趣")); assertTrue(sameWords("(n = 40)", "All (n = 40) stayed"))
    }
    @Test fun aQuestionSupportsNothing() {
        val e = Excerpt("e1", "p", "h", 0, "1", emptyList(), "First line.\nSecond line.", role = "Question", claim = "C"); val p = Doc("p", "Paper", Kind.PDF, project = "X", pdfHash = "h", excerpts = listOf(e, e.copy(id = "e2", role = "Support")))
        val t = ResearchTemplate.COMPARISON.create("X", claim = "C", projectDocs = listOf(p)).text; assertFalse("e1" in t.substringAfter("## Supporting").substringBefore("## Conflicting")); assertTrue("e1" in t.substringAfter("## Raising a question")); assertTrue("> First line.\n> Second line.\n" in t)
    }
    @Test fun thirtyPapersOfOneYearAllGetAKey() {
        val b = bibtex((1..60).map { Doc("d$it", "Memory", Kind.PDF, source = folio.Source(author = "Ann Lee; Bo Wu", date = "2020")) }); assertEquals(60, b.keys.values.toSet().size); assertTrue(b.keys.values.all { k -> k.all { it.isLetterOrDigit() } }, b.keys.values.toString()); assertTrue("author = {Ann Lee and Bo Wu}" in b.text)
    }
    @Test fun openCodeDoesNotSwallowTheReferences() {
        val e = Excerpt("e1", "p", "h", 0, "1", emptyList(), "Words."); val p = Doc("p", "Paper", Kind.PDF, pdfHash = "h", excerpts = listOf(e), source = folio.Source(author = "Ann Lee", date = "2020"))
        val t = portableMarkdown(Doc("d", "D", Kind.DRAFT, text = "It holds [Lee](folio://excerpt/e1).\n\n```\ncode"), listOf(p)).markdown; assertTrue("code\n```\n\n## References" in t, t)
    }
    @Test fun aSignMakesAnotherCard() {
        val cards = Studio.cards("Q: 5+3\nA: 8\n\nQ: 5-3\nA: 2"); assertEquals(2, cards.size); assertNotEquals(cards[0].key, cards[1].key); assertEquals(cards[0].was, cards[1].was, "what was kept before is still found"); Studio.Card("What doubled?", "Visits").let { assertEquals(it.was, it.key) }
    }
}
