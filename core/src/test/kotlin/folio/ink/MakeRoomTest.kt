package folio.ink

import folio.Stroke
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MakeRoomTest {
    private val pageHeight = 1024f

    @Test fun openingAGapMovesTheSelectedLineAndEverythingBelowItAndNothingElse() {
        val ink = InkFixtures()
        val lines = ink.paragraph(5, 100f)
        val all = lines.flatten()
        val selected = lines[2].take(3).map { it.id }.toSet()
        val plan = MakeRoom.plan(all, 0, selected, 40f, MakeRoom.Scope.SELECTION_AND_BELOW, pageHeight)
        assertTrue(plan.possible)
        assertEquals((lines[2] + lines[3] + lines[4]).map { it.id }.toSet(), plan.moved)
        val after = MakeRoom.apply(all, plan)
        for ((a, b) in all.zip(after)) {
            // Same ink, same id, same samples, pressure, group, link and transcript: only the offset moves.
            assertEquals(a.copy(dy = b.dy), b)
            assertEquals(if (a.id in plan.moved) a.dy + 40f else a.dy, b.dy)
        }
    }

    @Test fun undoingIsExactBecauseOnlyTheOffsetChanged() {
        val ink = InkFixtures()
        val lines = ink.paragraph(3, 100f)
        val all = lines.flatten()
        val line = lines[1].map { it.id }.toSet()
        val plan = MakeRoom.plan(all, 0, line, 32f, MakeRoom.Scope.SELECTION_AND_BELOW, pageHeight)
        val moved = MakeRoom.apply(all, plan)
        val back = MakeRoom.apply(moved, MakeRoom.plan(moved, 0, line, -32f, MakeRoom.Scope.SELECTION_AND_BELOW, pageHeight))
        assertEquals(all, back)
    }

    @Test fun aGroupMovesWholeEvenWhenOnlyPartIsBelowTheLine() {
        val ink = InkFixtures()
        val above = ink.word(60f, 100f, 3, group = "diagram")
        val below = ink.word(60f, 220f, 3, group = "diagram")
        val text = ink.word(300f, 220f, 3)
        val plan = MakeRoom.plan(above + below + text, 0, text.map { it.id }.toSet(), 30f, MakeRoom.Scope.SELECTION_AND_BELOW, pageHeight)
        assertTrue((above + below + text).all { it.id in plan.moved })
    }

    @Test fun inkThatCrossesTheLineStaysAndIsReported() {
        val ink = InkFixtures()
        val words = ink.paragraph(3, 100f).flatten()
        val margin = ink.stroke((0..40).map { 30f to 60f + it * 5f })
        val selected = setOf(words.first { it.box()!!.top > 130f }.id)
        val plan = MakeRoom.plan(words + margin, 0, selected, 30f, MakeRoom.Scope.SELECTION_AND_BELOW, pageHeight)
        assertTrue(margin.id in plan.crossing)
        assertFalse(margin.id in plan.moved)
        assertTrue(plan.possible)
    }

    @Test fun inkThatWouldLeaveThePageIsReportedAndCannotBeApplied() {
        val ink = InkFixtures()
        val lines = ink.paragraph(3, 900f, spacing = 50f)
        val all = lines.flatten()
        val plan = MakeRoom.plan(all, 0, lines[1].map { it.id }.toSet(), 80f, MakeRoom.Scope.SELECTION_AND_BELOW, pageHeight)
        assertFalse(plan.possible)
        assertTrue(plan.overflow.isNotEmpty())
        assertFailsWith<IllegalArgumentException> { MakeRoom.apply(all, plan) }
        // A canvas has no bottom.
        assertTrue(MakeRoom.plan(all, 0, lines[1].map { it.id }.toSet(), 80f, MakeRoom.Scope.SELECTION_AND_BELOW, null).possible)
    }

    @Test fun closingAGapStopsBeforeTheLineAbove() {
        val ink = InkFixtures()
        val lines = ink.paragraph(4, 100f, spacing = 90f)
        val all = lines.flatten()
        val selected = lines[2].map { it.id }.toSet()
        val room = MakeRoom.closable(all, 0, selected, MakeRoom.Scope.SELECTION_AND_BELOW, finite = true)
        assertTrue(room in 30f..80f, "room $room")
        assertTrue(MakeRoom.plan(all, 0, selected, -room, MakeRoom.Scope.SELECTION_AND_BELOW, pageHeight).possible)
        val tooFar = MakeRoom.plan(all, 0, selected, -(room + 12f), MakeRoom.Scope.SELECTION_AND_BELOW, pageHeight)
        assertFalse(tooFar.possible)
        assertTrue(lines[1].any { it.id in tooFar.collisions }, "the line above is shown as the obstacle")
    }

    @Test fun movingOnlyTheSelectionReportsWhatItWouldLandOn() {
        val ink = InkFixtures()
        val lines = ink.paragraph(3, 100f, spacing = 40f)
        val all = lines.flatten()
        val plan = MakeRoom.plan(all, 0, lines[0].map { it.id }.toSet(), 40f, MakeRoom.Scope.SELECTION_ONLY, pageHeight)
        assertEquals(lines[0].map { it.id }.toSet(), plan.moved)
        assertFalse(plan.possible)
        assertTrue(lines[1].any { it.id in plan.collisions })
    }

    @Test fun otherPagesAreNeverTouched() {
        val ink = InkFixtures()
        val here = ink.paragraph(2, 100f).flatten()
        val there: List<Stroke> = ink.paragraph(2, 100f).flatten().map { it.copy(id = "p1-${it.id}", page = 1) }
        val plan = MakeRoom.plan(here + there, 0, setOf(here.first().id), 20f, MakeRoom.Scope.SELECTION_AND_BELOW, pageHeight)
        assertTrue(plan.moved.none { it.startsWith("p1-") })
    }
}
