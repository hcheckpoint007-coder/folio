package folio.study

import folio.find.Connect
import folio.find.Note
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlanTest {
    @Test fun thePlanFitsTheTimeAndGoesWhereThePersonFeelsLeastSure() {
        val chapters = listOf("Limits", "Derivatives", "Integrals")
        for (minutes in listOf(15, 45, 90, 180, 241)) {
            val even = ExamPlan.make(chapters, minutes); assertEquals(minutes, ExamPlan.total(even), "$minutes")
            assertTrue(even.last().kind == Block.Kind.RECALL)
        }
        val p = ExamPlan.make(chapters, 180, mapOf("Limits" to 5, "Derivatives" to 3, "Integrals" to 1))
        fun study(c: String) = p.filter { it.what == c }.sumOf { it.minutes }
        assertTrue(study("Integrals") > study("Derivatives") && study("Derivatives") > study("Limits"), "$p")
        assertEquals(180, ExamPlan.total(p))
        assertTrue(p.none { it.kind == Block.Kind.STUDY && it.minutes > 25 })
        val again = ExamPlan.rebalance(chapters, 60, setOf("Limits"))
        assertTrue(again.filter { it.what == "Limits" }.sumOf { it.minutes } > again.filter { it.what == "Integrals" }.sumOf { it.minutes })
    }

    @Test fun connectionsShowWhatMatchedAndNeverClaimAgreement() {
        val here = Note("a", "Feeder", "The feeder receives three visits per minute in the morning.", tags = listOf("birds"))
        val notes = listOf(here, Note("b", "Afternoon count", "Afternoon visits to the feeder were one per minute."), Note("c", "Recipes", "Bake the bread at high heat."),
            Note("d", "Bird list", "Sparrows and robins.", tags = listOf("birds")))
        val links = Connect.rank(here, notes)
        assertEquals("b", links.first().note.id); assertTrue("feeder" in links.first().words && "visits" in links.first().words)
        assertTrue(links.any { it.note.id == "d" && "birds" in it.tags }); assertTrue(links.none { it.note.id == "c" }, "no match is no link")
        assertTrue(links.first().there.contains("Afternoon"))
    }
}
