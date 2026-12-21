package folio.assistant

import folio.*
import kotlin.test.*

class StudioTest {
    @Test fun cardsAreReadFromUntidyAnswersAndHalfCardsAreDropped() {
        val cards = Studio.cards("Here are your cards:\n\n**Q1:** What doubled?\n**A:** Visits,\nafter sunrise.\n\nQ: No answer here\n\n- Q: ఏమిటి?\n- A: పక్షులు\nQ: What doubled?\nA: again")
        assertEquals(listOf("What doubled?" to "Visits,\nafter sunrise.", "ఏమిటి?" to "పక్షులు"), cards.map { it.front to it.back })
        assertEquals(cards, Studio.cards(Studio.write(cards)), "a saved deck reads back the same")
    }
    @Test fun aQuizKeepsOnlyQuestionsWithOneRightOption() {
        val q = Studio.quiz("1. When were visits highest?\nA) Noon\nB) After sunrise\nC) Night\nAnswer: B\nWhy: They doubled then.\n\nQ2: Broken?\nA) Yes\nAnswer: D\n\n**Question 3:** Which?\n(A) One\n(B) Two\n**Correct answer:** (A) One")
        assertEquals(2, q.size); assertEquals("When were visits highest?", q[0].text); assertEquals(1, q[0].right); assertEquals("They doubled then.", q[0].why); assertEquals(listOf("One", "Two"), q[1].options)
    }
    @Test fun rememberedCardsWaitLongerAndForgottenOnesComeBackToday() {
        var m = Studio.Memory(); val gaps = ArrayList<Long>(); var day = 100L
        repeat(5) { m = Studio.after(m, Studio.Grade.GOOD, day); gaps += m.due - day; day = m.due }
        assertEquals(listOf(1L, 3L, 7L, 16L, 35L), gaps)
        assertEquals(Studio.Memory(0, day), Studio.after(m, Studio.Grade.AGAIN, day))
        assertTrue(Studio.after(m, Studio.Grade.EASY, day).due > Studio.after(m, Studio.Grade.GOOD, day).due && Studio.after(m, Studio.Grade.HARD, day).due > day)
        repeat(20) { m = Studio.after(m, Studio.Grade.EASY, day) }; assertEquals(day + 300, m.due)
    }
    @Test fun aMapNeverPutsTwoBoxesInOnePlace() {
        val root = Studio.outline("Garden birds\n- Visits\n  - Sunrise\n  - Noon\n    - Heat\n- Feeders\n  - Seed", "x")
        assertEquals("Garden birds", root.text); assertEquals(listOf("Visits", "Feeders"), root.children.map { it.text }); assertEquals("Heat", root.children[0].children[1].children.single().text)
        val placed = Studio.place(root, 40f, 40f, { it.length * 7f })
        assertEquals(7, placed.size)
        for (a in placed) for (b in placed) if (a !== b) assertTrue(kotlin.math.abs(a.y - b.y) >= 33.9f || a.x + a.width < b.x || b.x + b.width < a.x, "${a.text} ${b.text}")
        for (p in placed) p.parent?.let { assertTrue(it.x + it.width < p.x) }
        assertEquals("Fallback", Studio.outline("- only a list", "Fallback").text)
    }
    @Test fun marksBelongToLinesThatExist() {
        val marks = Studio.marks("L1 GOOD: fine\n- **L3** FIX: the sign changes\nLine 9: WRONG - not there\nC2: NOT SUPPORTED: says the opposite\nLet me know!", 4)
        assertEquals(listOf(1 to Studio.Verdict.GOOD, 3 to Studio.Verdict.FIX, 2 to Studio.Verdict.FIX), marks.map { it.number to it.verdict })
        assertEquals("the sign changes", marks[1].note)
    }
    @Test fun titlesAndTagsAreCleaned() {
        assertEquals(Studio.Names("Birds at sunrise", listOf("garden-birds", "data", "పక్షులు")), Studio.names("**Title:** \"Birds at sunrise\"\nTags: #Garden birds, data, పక్షులు, !, data"))
        assertNull(Studio.names("I cannot help with that."))
    }
    @Test fun theRightPassagesAreFoundWithTheirPagesAndAnswersPointBackToThem() {
        val paper = Doc(id = "p", title = "Feeder study", kind = Kind.PDF, pages = 3, pageText = listOf("Methods were simple and clear here.", "Visits doubled in the hour after sunrise. Noon was quiet.", "Thanks to everyone who helped out."))
        val note = Doc(id = "n", title = "Recipe", text = "Flour, water and salt in a bowl.")
        val words = Studio.words("What do my notes say about visits at sunrise?")
        assertEquals(listOf("visits", "sunrise"), words)
        val found = Studio.best(Studio.pieces(paper) + Studio.pieces(note), words)
        assertEquals(listOf("p" to 1), found.map { it.doc to it.page })
        assertTrue(Studio.numbered(found).startsWith("[1] Feeder study, p. 2\nVisits doubled"))
        val answer = "They doubled [1], and [7] is not a source [1, 3]."
        assertEquals(listOf("1", "1"), Studio.pointers(answer, 1).map { answer.substring(it.first) })
        val long = Doc(id = "l", text = (1..200).joinToString("\n\n") { "Paragraph $it talks about visits and other matters at some length." })
        val pieces = Studio.pieces(long); assertTrue(pieces.size > 10 && pieces.all { it.text.length <= 900 && long.text.startsWith(it.text.take(20), it.offset!! + long.text.substring(it.offset!!).indexOf(it.text.take(20))) })
        assertEquals(5, Studio.best(pieces, listOf("visits")).size, "one long note cannot crowd out the rest")
    }
    @Test fun eachCitationIsPairedWithTheSentenceItSupports() {
        val c = Studio.claims("Birds eat early. Visits doubled after sunrise [Wren, p. 2](folio://excerpt/e1). Noon is quiet (see [Wren, p. 3](folio://excerpt/e2)).\n\n[Wren, p. 4](folio://excerpt/e3) shows that rain matters little.")
        assertEquals(listOf("Visits doubled after sunrise" to "e1", "Noon is quiet (see" to "e2", "shows that rain matters little" to "e3"), c.map { it.text to it.excerpt })
    }
    @Test fun aTalkHasTwoVoices() = assertEquals(listOf(true to "Why sunrise? Really?", false to "Because it is cool."), Studio.talk("Intro\nA: Why sunrise?\nReally?\n**B:** Because it is cool."))
}
