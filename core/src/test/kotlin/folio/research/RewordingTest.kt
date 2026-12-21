package folio.research

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RewordingTest {
    private fun all(a: String, b: String) = Rewording(a, b).also { r -> assertEquals(b, r.with(r.changes.indices.toSet())); assertEquals(a, r.with(emptySet())) }
    @Test fun eachChangeCanBeTakenOrLeft() {
        val r = all("Retrieval practice always improves memory for everyone.", "Retrieval practice improved recall after one day in 40 students."); assertTrue(r.changes.isNotEmpty())
        val s = all("It helps all students, and it lasts.", "It helps most students, and it may last."); assertEquals(listOf("all" to "most", "lasts" to "may last"), s.changes.map { it.old to it.new }); assertEquals("It helps most students, and it lasts.", s.with(setOf(0))); assertEquals("It helps all students, and it may last.", s.with(setOf(1)))
        assertEquals(0, all("The same.", "The same.").changes.size); all("", "New words."); all("Old words.", ""); assertEquals(1, all("The gap was 14 points.", "The gap was 14 points after one day.").changes.size)
    }
    @Test fun linksFormulasNumbersAndSourcesAreNotLostInSilence() {
        val r = all("The gap was 14% [Paper A](folio://excerpt/x) with \$d = 2\$ [E1].", "The gap was large with \$d = 2\$."); assertTrue(r.changes.any { c -> "14%" in c.loses && "[Paper A](folio://excerpt/x)" in c.loses }); assertTrue(r.safe.size < r.changes.size); assertTrue("folio://excerpt/x" in r.with(r.safe) && "14%" in r.with(r.safe))
        assertTrue(all("It was 14% then.", "Then it was 14% again.").changes.all { it.loses.isEmpty() })
    }
    @Test fun otherScriptsAndEmojiStayWhole() {
        val r = all("జ్ఞాపకశక్తి అందరికీ మెరుగుపడింది 👍🏽 today.", "జ్ఞాపకశక్తి కొందరికి మెరుగుపడింది 👍🏽 today."); assertEquals(listOf("అందరికీ" to "కొందరికి"), r.changes.map { it.old to it.new })
        val random = java.util.Random(5); val words = listOf("it", "helps", "some", "14%", ",", " ", " ", "👍", "కొందరికి", "\$x\$", "\n"); repeat(300) { fun t() = (0 until random.nextInt(14)).joinToString("") { words[random.nextInt(words.size)] }
        val a = t(); val b = t(); val w = all(a, b); for (k in w.changes.indices) w.with(setOf(k)) }
    }
}
