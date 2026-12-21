package folio.research

import folio.answer.Reader
import folio.compute.Exact
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExercisesTest {
    private val day = LocalDate.of(2026, 12, 20); private fun x(s: Exercise.Skill, vararg n: Long) = Exercise(s, n.toList())
    @Test fun rightIsRightInEveryWayOfWritingIt() {
        val p = x(Exercise.Skill.POINTS, 72, 58); for (t in listOf("14", "14 points", "14 percentage points", "14%", " 14.0 ")) assertEquals(true, p.judge(t).right, t); for (t in listOf("15", "-14", "0.14")) assertEquals(false, p.judge(t).right, t); assertTrue("higher the first is in percent" in p.judge("24.1%").says); assertTrue("sign" in p.judge("-14").says); for (t in listOf("", "many", "1/0")) assertNull(p.judge(t).right, t)
        val g = x(Exercise.Skill.TOGETHER, 9, 10, 54, 90); for (t in listOf("63%", "63", "0.63", "63/100", "63.0 %")) assertEquals(true, g.judge(t).right, t); assertTrue("same size" in g.judge("75%").says); assertTrue("more than 100" in g.judge("163").says); assertEquals(false, g.judge("64").right); assertNull(g.judge("0.6").right)
        val s = x(Exercise.Skill.SHARE, 0, 2, 4); for (t in listOf("73.1%", "0.73", "73", "0.7311", "73.106%")) assertEquals(true, s.judge(t).right, t); assertTrue("without dividing" in s.judge("88%").says); assertTrue("first word" in s.judge("26.9%").says); assertNull(s.judge("0.7").right); assertEquals(false, s.judge("1").right); assertEquals(false, s.judge("0").right); assertTrue("73.11%" in s.worked, s.worked)
        val t = x(Exercise.Skill.TURN, 2, -8, 1); assertEquals("y = 2x² − 8x + 1. At which x does it turn?", t.ask); assertEquals(true, t.judge("x = 2").right); assertTrue("turned round" in t.judge("-2").says); assertTrue("Half" in t.judge("4").says); assertEquals(true, x(Exercise.Skill.TURN, -3, 4, 0).judge("2/3").right); assertEquals(true, x(Exercise.Skill.TURN, -3, 4, 0).judge("0.67").right); assertNull(x(Exercise.Skill.TURN, -3, 4, 0).judge("0.7").right)
        assertEquals(true, x(Exercise.Skill.RELATIVE, 72, 58).judge("24.1").right); assertEquals(true, x(Exercise.Skill.RELATIVE, 72, 58).judge("24%").right); assertTrue("points between" in x(Exercise.Skill.RELATIVE, 72, 58).judge("14").says)
    }
    /** Every new question has an answer that its own checker takes, hints, and no slip that is the right answer. */
    @Test fun freshQuestionsCanBeAnswered() { for (k in Exercise.Skill.entries) { val seen = HashSet<List<Long>>(); for (seed in 1L..300L) { val e = x(k, 9, 10, 54, 90).copy(n = when (k) { Exercise.Skill.TURN -> listOf(1L, 2L, 3L); Exercise.Skill.SHARE -> listOf(0L, 2L, 4L); else -> listOf(72L, 58L, 1L, 2L) }).fresh(seed); seen += e.n; assertEquals(e, x(k, *e.n.toLongArray())); assertTrue(e.judge(e.answer.decimal(java.math.MathContext(12)).setScale(4, java.math.RoundingMode.HALF_EVEN).toPlainString() + if (k == Exercise.Skill.SHARE || k == Exercise.Skill.TOGETHER || k == Exercise.Skill.RELATIVE) "%" else "").right == true, "$e ${e.answer}"); assertTrue(e.hints.size == 2 && e.worked.isNotBlank()); for (s in e.slips) assertTrue(s.first != e.answer); if (k == Exercise.Skill.TOGETHER) assertTrue(e.n[0] <= e.n[1] && e.n[2] <= e.n[3]) }; assertTrue(seen.size > 25, "$k ${seen.size}") } }
    @Test fun questionsComeFromWhatStandsInAnAnswer() {
        val b = Reader.read("It was 72% against 58% [E1].\n\n```graph\ny = 2x^2 - 8x + 1\n```\n\n```rates\nA: easy 9/10, hard 54/90\nB: easy 72/90, hard 5/10\n```\n\n```attention\nsize: 4\nscores: 0, 2\n```\n\n```graph\ny = 3\n```\n\nIn 2019 it was 5%, 6% and 7%.").blocks; val e = Exercise.from(b, "this answer"); assertEquals(Exercise.Skill.entries.toSet(), e.map { it.skill }.toSet()); assertEquals(listOf(2L, -8L, 1L), e.first { it.skill == Exercise.Skill.TURN }.n); assertTrue(e.all { it.from == "this answer" }); assertEquals(0, Exercise.from(Reader.read("Nothing with numbers.").blocks, "").size)
        assertEquals(2, Exercise.from(Finding(Reading("a", "51".toBigDecimal(), "%"), Reading("b", "50".toBigDecimal(), "%")), "p").size); assertEquals(0, Exercise.from(Finding(Reading("a", "51".toBigDecimal(), "ms"), Reading("b", "50".toBigDecimal(), "ms")), "p").size); assertEquals(0, Exercise.from(Finding(Reading("a", "51.5".toBigDecimal(), "%"), Reading("b", "50".toBigDecimal(), "%")), "p").size)
    }
    @Test fun aRecordIsANoteAndSaysOnlyWhatWasShown() {
        val w = Exercise.Skill.POINTS.title; var d = newRecord("Memory", true); assertTrue(d.localOnly); assertEquals(0, d.attempts().size); fun add(after: Long, h: Help, right: Boolean, note: String = "72, 58 → 14") { d = d.recording(Attempt(day.plusDays(after), w, h, right, note)) }
        add(0, Help.NONE, false, "72, 58 → 24.1: That is how much higher · the first is"); add(0, Help.HINT, true); assertTrue("Not yet right without help" in d.attempts().standing(day)[0].says); assertEquals(day.plusDays(1), d.attempts().standing(day)[0].due); add(1, Help.NONE, true); add(1, Help.NONE, true); val one = d.attempts().standing(day.plusDays(1))[0]; assertTrue("2 times, on 1 day" in one.says, one.says); assertEquals(day.plusDays(2), one.due)
        add(4, Help.NONE, true); assertEquals(day.plusDays(7), d.attempts().standing(day.plusDays(4))[0].due); add(5, Help.NONE, false, "60, 40 → 50: That is how much higher , the first is"); val back = d.attempts().standing(day.plusDays(5))[0]; assertEquals(day.plusDays(6), back.due); assertTrue("2 times: That is how much higher , the first is" in back.says, back.says); assertFalse("master" in d.text.lowercase() + back.says.lowercase()); assertEquals(day.plusDays(40), d.attempts().standing(day.plusDays(40))[0].due)
        // A line that is taken out is forgotten, and so is everything once the note is gone.
        val less = d.copy(text = d.text.lines().filter { "not yet" !in it }.joinToString("\n")); assertTrue("higher" !in less.attempts().standing(day)[0].says); assertEquals(0, d.copy(deleted = true).attempts().size); assertNull(listOf(d.copy(deleted = true)).record("Memory")); assertEquals(d, listOf(d).record("Memory")); assertFailsWith<IllegalArgumentException> { folio.Doc().recording(Attempt(day, w, Help.NONE, true, "")) }
    }
    @Test fun memoryIsComparedOnlyWhereItCanBe() { val q = "40 participants recalled 72% with retrieval and 58% with rereading."; assertEquals(listOf("Stands there: 72%.", "Does not stand there: 60%.", "You left out: 40, 58%."), recalled("It was 72% and 60%", q)); assertEquals(listOf("Stands there: 40, 72%, 58%."), recalled("72 vs 58 in 40 people", q)); assertEquals(1, recalled("", q).size); assertEquals(listOf("There is no number in it to compare."), recalled("it helps", "It helps."))
        assertEquals(2 to "Folio gets 14, not 15", firstSlip("40 + 32 = 72\n72 - 58 = 15\n15 * 2 = 31")); assertNull(firstSlip("72 - 58 = 14\nso it helps\nx = y")) }
    /** 60 against 56 is 7.14% more. “7” is that, rounded too far, and no mistake of thinking. */
    @Test fun aRoundedRightAnswerIsNotCalledAMistake() { val e = x(Exercise.Skill.RELATIVE, 60, 56); val j = e.judge("7"); assertNull(j.right, j.says); assertEquals("", j.slip); assertTrue("one more place" in j.says); assertEquals(true, e.judge("7.1").right); assertTrue("first value" in e.judge("6.67").says); assertNull(x(Exercise.Skill.TURN, -3, 4, 0).judge("0.7").right); val s = x(Exercise.Skill.SHARE, 0, 2, 4); assertEquals(true, s.judge("73%").right) }
    @Test fun aPrivateTryGoesOnlyIntoAPrivateRecord() { val open = newRecord("M", false); val shut = newRecord("M", true); assertEquals(open, listOf(shut, open).record("M")); assertEquals(shut, listOf(open, shut).record("M", true)); assertNull(listOf(open).record("M", true)); assertEquals(shut, listOf(shut).record("M")) }
}
