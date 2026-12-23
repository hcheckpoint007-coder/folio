package folio.tasks

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChecklistTest {
    /** The acceptance example of the brief, word for word. */
    @Test fun theBriefsExample() {
        val rows = Checklist.from("Mira will send the draft Friday. Could Dev review it? Do not book flights. Update — Mira will send it Monday instead. [x] Room reserved. [ ] Attach the budget.")
        val draft = rows.single { it.action == "send the draft" }
        assertEquals("Mira", draft.owner); assertEquals("Monday", draft.due); assertEquals("due Friday → Monday", draft.change); assertEquals(2, draft.sources.size)
        assertEquals(1, rows.count { it.owner == "Mira" }, "one draft action with Mira, not two")
        val dev = rows.single { "Dev" in it.action }; assertEquals(Status.QUESTION, dev.status); assertNull(dev.owner)
        assertEquals(Status.PROHIBITED, rows.single { "flights" in it.action }.status)
        assertEquals(Status.COMPLETED, rows.single { it.action == "Room reserved" }.status)
        val budget = rows.single { it.action == "Attach the budget" }; assertEquals(Status.PROPOSED, budget.status); assertNull(budget.owner); assertNull(budget.due)
        val written = Checklist.write(rows)
        assertTrue("Dev" !in written && "flights" !in written, written)
        assertTrue("- [x] Room reserved" in written && "- [ ] Attach the budget" in written && "owner: Mira · due: Monday · due Friday → Monday" in written, written)
    }

    @Test fun noOwnerFromIAndNoDateIsResolved() {
        val rows = Checklist.from("I will call the venue on Friday.\nBuy stamps")
        assertNull(rows[0].owner); assertEquals("Friday", rows[0].due); assertEquals(Status.UNRESOLVED, rows[0].status)
        assertEquals("Buy stamps", rows[1].action); assertEquals(Status.UNRESOLVED, rows[1].status)
    }

    @Test fun aSecondRunKeepsWhatWasKeptAndOnlyAddsWhatIsNew() {
        val first = Checklist.from("[ ] Attach the budget.").map { it.copy(status = Status.COMPLETED, action = "Attach the final budget") }
        val (kept, added) = Checklist.diff(first, Checklist.from("[ ] Attach the budget. [ ] Print the agenda."))
        assertEquals(first, kept); assertEquals(listOf("Print the agenda"), added.map { it.action })
    }

    @Test fun headingsAndWorkedOutSumsAreNotTasks() {
        assertEquals(listOf("Print 15 copies at ₹8 each"), Checklist.from("# Printing\nPrint 15 copies at ₹8 each\nTotal for copies: 15 × ₹8 = ₹120").map { it.action })
    }

    @Test fun ordinarySentencesHaveNoOwnerNoDueDayAndNoUpdate() {
        for (t in listOf("Introduction to algebra", "Welcome to the course", "There will be rain on Friday.", "It should work by Monday.", "The author uses wood instead of steel.")) {
            val r = Checklist.from(t).single(); assertNull(r.owner, t); assertNull(r.due, t); assertNull(r.change, t); assertEquals(Status.UNRESOLVED, r.status, t) }
        assertNull(Checklist.from("Buy wood\nThe author uses wood instead of steel.").first().change, "a comparison updates no row")
        // “We” is nobody by name, and the day still stands.
        val we = Checklist.from("We will meet on Friday.").single(); assertNull(we.owner); assertEquals("Friday", we.due)
    }

    @Test fun aNamedPersonAndARealUpdateStillCount() {
        val rows = Checklist.from("Mira will send the draft Friday.\nMira will send it Monday instead of Friday.\nDev must book the room.")
        assertEquals(listOf("Mira", "Dev"), rows.map { it.owner }); assertEquals("Monday", rows[0].due); assertEquals("due Friday → Monday", rows[0].change)
        assertEquals("updated", Checklist.from("Buy the red paint\nBuy the blue paint instead.").single().change)
        assertEquals("an update with nothing earlier to update", Checklist.from("Update: the hall is closed").single().change)
    }
}
