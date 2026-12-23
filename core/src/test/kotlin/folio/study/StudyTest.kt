package folio.study

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class StudyTest {
    private val note = "The feeder receives three visits per minute. Spaced practice means reviewing just before you would forget.\n" +
        "Retrieval: recalling something from memory without looking.\n2(x + 3) = 10\ny = x² + 2x + 1"

    @Test fun cardsComeFromTheTextAndSayWhere() {
        val cards = Cards.from(note, "d1", "Feeder")
        assertTrue(cards.any { it.kind == Card.Kind.CLOZE && it.front == "The feeder receives ____ visits per minute." && it.back == "three" })
        assertTrue(cards.any { it.kind == Card.Kind.DEFINITION && it.front == "What is Retrieval?" && it.back.startsWith("recalling") })
        assertTrue(cards.any { it.front == "What does Spaced practice mean?" })
        assertTrue(cards.any { it.kind == Card.Kind.MATHS && it.front == "Solve 2(x + 3) = 10" && it.back == "x = 2" })
        assertTrue(cards.any { it.front.startsWith("Where is the turning point") && it.back == "(−1, 0)" })
        // Nothing is invented: every answer is in the note or is exact arithmetic on a line of it.
        for (c in cards) assertTrue(c.kind == Card.Kind.MATHS || c.back in note, "$c")
        for (c in cards) assertEquals("d1", c.from?.doc)
        val saved = Cards.write(cards); assertTrue("From: Feeder" in saved)
        assertEquals(cards.size, folio.assistant.Studio.cards(saved).size, "older readers still read every card")
    }

    @Test fun answersAreMarkedByRulesForgivingOnlyFormNotContent() {
        assertTrue(Words.same("three", "3")); assertTrue(Words.same("Three visits.", "three visit")); assertTrue(Words.same("retrieval", "Retrieval"))
        assertTrue(!Words.same("three", "four")); assertTrue(!Words.same("", ""))
    }

    @Test fun testMeAsksChoosesAndWorksAndMarksHonestly() {
        val easy = TestMe.make(note, "d1", "Feeder", Level.EASY)
        val choice = easy.first { it.kind == Question.Kind.CHOICE && it.answer == "three" }
        assertEquals(3, choice.options.size); assertTrue("three" in choice.options)
        assertTrue(choice.explain.startsWith("From your note:"))
        assertIs<TestMe.Mark.Right>(TestMe.mark(choice, "3"))
        assertIs<TestMe.Mark.Wrong>(TestMe.mark(choice, "four"))
        val hard = TestMe.make(note, "d1", "Feeder", Level.HARD)
        assertTrue(hard.filter { it.kind != Question.Kind.WORKING }.all { it.kind == Question.Kind.SHORT })
        val work = hard.first { it.kind == Question.Kind.WORKING }
        assertEquals("x = 2", work.answer)
        assertEquals("Expand the brackets first.", work.hints.first())
        assertTrue(work.hints.none { "x = 2" in it }, "no hint gives the answer away: ${work.hints}")
        assertIs<TestMe.Mark.Right>(TestMe.mark(work, "2x + 6 = 10\n2x = 4\nx = 2"))
        val wrong = TestMe.mark(work, "2x + 3 = 10\nx = 3.5"); assertIs<TestMe.Mark.Step>(wrong); assertEquals(1, (wrong as TestMe.Mark.Step).line)
        assertIs<TestMe.Mark.Wrong>(TestMe.mark(work, "2x + 6 = 10"))
        assertTrue("Worked on this tablet" in work.explain && "x = 2" in work.explain)
    }

    /** What the second outside review found; each was wrong before. */
    @Test fun whatTheSecondReviewFoundStaysFixed() {
        assertTrue(!Words.same("-5", "5")); assertTrue(!Words.same("2+3", "2-3")); assertTrue(Words.same("−5", "-5")); assertTrue(Words.same("2.50", "2.5"))
        val work = TestMe.make("x^2 = 1", "d", "t", Level.HARD).single()
        assertIs<TestMe.Mark.Right>(TestMe.mark(work, "x = -1 or x = 1"))
        assertTrue(TestMe.mark(work, "x = 1") !is TestMe.Mark.Right, "one of two roots is not enough")
        assertIs<TestMe.Mark.Wrong>(TestMe.mark(work, "   \n  "))
        assertIs<TestMe.Mark.Wrong>(TestMe.mark(TestMe.make("x = 5", "d", "t", Level.HARD).single(), " "))
        val cubic = TestMe.mark(TestMe.make("x + 1 = 3", "d", "t", Level.HARD).single(), "x^3 = 8"); assertTrue(cubic !is TestMe.Mark.Right)
        val vertex = Cards.from("y = x² + 2x + 1", "d", "t").first { it.front.startsWith("Where is the turning point") }
        assertEquals("y = x² + 2x + 1", vertex.from?.quote)
        assertTrue(Cards.definitions("Question: What is gravity?").isEmpty())
        val msg = folio.compute.Algebra.check(folio.compute.Algebra.read("x < 2"), folio.compute.Algebra.read("x > 2"))
        assertTrue(msg != null && "turns the comparison round" !in msg, "$msg")
    }

    @Test fun aBlankNeverHidesPartOfANumberAndHintsKeepTheAnswerBack() {
        val (q, a) = Cards.cloze("The dose was 2.5 mg taken twice daily with water.")!!
        assertEquals("2.5", a); assertTrue("____ mg" in q && "2.5" !in q, q)
        val darwin = TestMe.make("In 1859, Darwin published his book about natural selection.", "d", "t", Level.HARD).single()
        assertTrue(darwin.hints.none { "1859" in it }, "${darwin.hints}")
    }

    @Test fun aStepFolioCannotCheckIsSaidAndNotMarkedWrong() {
        val q = TestMe.make("x + 1 = 3", "d", "t", Level.HARD).single()
        val open = assertIs<TestMe.Mark.Open>(TestMe.mark(q, "x^3 = 8\nx = 2")); assertTrue("Folio cannot tell whether line 1 follows" in open.why, open.why)
        assertEquals(3, assertIs<TestMe.Mark.Step>(TestMe.mark(q, "x^3 = 8\n2x = 4\nx = 3")).line, "a wrong step is still found")
        // An open step before a last line of several roots stays open, whatever those roots are.
        val roots = TestMe.make("x^2 = 1", "d", "t", Level.HARD).single(); assertIs<TestMe.Mark.Open>(TestMe.mark(roots, "x^3 = 8\nx = -1 or x = 1"))
    }
}
