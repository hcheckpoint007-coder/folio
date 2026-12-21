package studio.folio.tablet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteViewportTest {
    @Test fun thePaperStaysOnScreenAtEveryZoomAndDrag() {
        var cases = 0
        for (view in listOf(320f, 600f, 1280f, 2560f)) for (scale in listOf(.03f, .5f, .9f, 1f, 1.5f, 3f, 10f)) {
            val paper = view * scale
            for (margin in listOf(0f, 96f, 112f, 5000f)) for (i in -100..100) {
                val x = NoteViewport.limit(i * view / 4, view, paper, margin)
                assertTrue("Some paper is on screen", x < view && x + paper > 0)
                // The middle of the screen is always paper once the sheet is as large as the screen.
                if (paper >= view) assertTrue(view / 2 in x..(x + paper))
                // A sheet smaller than the screen is never cut off.
                if (paper < view) assertTrue(x >= -paper * .5f - .01f && x + paper <= view + paper * .5f + .01f)
                // The surround never takes more than a fifth of the screen.
                assertTrue(x <= maxOf(view - paper, 0f) + view * .2f + .01f && x + paper >= minOf(paper, view) - view * .2f - .01f)
                assertEquals("Limiting twice changes nothing", x, NoteViewport.limit(x, view, paper, margin), 0f)
                cases++
            }
        }
        assertEquals(22512, cases)
    }

    @Test fun aSmallMoveInsideTheLimitsIsKeptExactly() {
        assertEquals(10f, NoteViewport.limit(10f, 1000f, 1000f, 96f), 0f)
        assertEquals(-96f, NoteViewport.limit(-500f, 1000f, 1000f, 96f), 0f)
        assertEquals(96f, NoteViewport.limit(500f, 1000f, 1000f, 96f), 0f)
        // Zoomed in, the far edge can be brought to the same margin and no further.
        assertEquals(-2096f, NoteViewport.limit(-90000f, 1000f, 3000f, 96f), 0f)
    }

    @Test fun brokenNumbersNeverMoveThePaperAway() {
        assertEquals(0f, NoteViewport.limit(Float.NaN, 1000f, 1000f, 96f), 0f)
        assertEquals(250f, NoteViewport.limit(Float.NaN, 1000f, 500f, 96f), 0f)
        assertEquals(0f, NoteViewport.limit(Float.POSITIVE_INFINITY, 1000f, 1000f, 96f), 0f)
        assertEquals(0f, NoteViewport.limit(40f, 0f, 1000f, 96f), 0f)
        assertEquals(0f, NoteViewport.limit(40f, 1000f, Float.NaN, 96f), 0f)
        assertEquals(40f, NoteViewport.limit(40f, 1000f, 900f, Float.NaN), 0f)
    }
}
