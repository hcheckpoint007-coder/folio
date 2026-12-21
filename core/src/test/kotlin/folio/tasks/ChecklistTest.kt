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
}
