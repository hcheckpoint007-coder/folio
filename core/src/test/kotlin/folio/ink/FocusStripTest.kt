package folio.ink

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FocusStripTest {
    private val page = FocusStrip.Page(left = 48f, right = 720f, height = 1024f, spacing = 32f)

    @Test fun stripAndPageCoordinatesAreExactInversesAtEveryZoom() {
        for (width in listOf(80f, 160f, 240f, 400f)) {
            val window = FocusStrip.Window(100f, 300f, width, 32f)
            for (viewWidth in listOf(600f, 1200f, 1847f)) for (x in listOf(0f, 13.7f, 400f, 599f)) for (y in listOf(0f, 7.3f, 80f)) {
                val p = window.toPage(x, y, viewWidth)
                val v = window.toView(p.x, p.y, viewWidth)
                assertTrue(abs(v.x - x) < 1e-3f && abs(v.y - y) < 1e-3f, "round trip at $width/$viewWidth: ($x,$y) -> $v")
            }
        }
    }

    @Test fun writingToTheEndOfTheWindowShiftsItAlongTheLine() {
        val window = FocusStrip.start(page, 200f, 240f)
        val word = Box(window.left + 150f, 204f, window.left + 210f, 228f)
        val next = FocusStrip.afterContact(window, word, window.left + 140f, page, auto = true)
        assertEquals(FocusStrip.Step.SHIFT, next.step)
        assertTrue(next.window.left > window.left && word.right in next.window.left..next.window.right)
        assertEquals(window.top, next.window.top)
    }

    @Test fun aDotACorrectionOrWritingMidWindowNeverMovesIt() {
        val window = FocusStrip.start(page, 200f, 240f)
        val dot = Box(window.left + 220f, 210f, window.left + 222f, 212f)
        assertEquals(FocusStrip.Step.STAY, FocusStrip.afterContact(window, dot, window.left + 200f, page, true).step)
        val correction = Box(window.left + 40f, 204f, window.left + 90f, 226f)
        assertEquals(FocusStrip.Step.STAY, FocusStrip.afterContact(window, correction, window.left + 200f, page, true).step)
        val middle = Box(window.left + 60f, 204f, window.left + 120f, 226f)
        assertEquals(FocusStrip.Step.STAY, FocusStrip.afterContact(window, middle, window.left + 50f, page, true).step)
        val end = Box(window.left + 150f, 204f, window.left + 230f, 226f)
        assertEquals(FocusStrip.Step.STAY, FocusStrip.afterContact(window, end, window.left + 140f, page, auto = false).step)
    }

    @Test fun theEndOfALineWrapsToTheNextAndTheEndOfThePageAsksFirst() {
        val atEnd = FocusStrip.Window(page.right - 240f, 200f, 240f, 32f)
        val word = Box(page.right - 40f, 204f, page.right - 2f, 226f)
        val wrapped = FocusStrip.afterContact(atEnd, word, page.right - 50f, page, true)
        assertEquals(FocusStrip.Step.NEXT_LINE, wrapped.step)
        assertEquals(page.left, wrapped.window.left)
        assertEquals(232f, wrapped.window.top)
        val last = FocusStrip.Window(page.right - 240f, 1024f - 40f, 240f, 32f)
        val end = FocusStrip.afterContact(last, word.copy(top = 990f, bottom = 1010f), page.right - 50f, page, true)
        assertEquals(FocusStrip.Step.PAGE_END, end.step)
        assertEquals(last, end.window, "the strip stays put until the person decides")
        val canvas = page.copy(height = null)
        assertEquals(FocusStrip.Step.NEXT_LINE, FocusStrip.nextLine(last, canvas).step)
    }

    @Test fun variableLineSpacingIsHonoured() {
        val wide = page.copy(spacing = 48f)
        val window = FocusStrip.start(wide, 100f, 240f)
        assertEquals(48f, window.height)
        assertEquals(148f, FocusStrip.nextLine(window, wide).window.top)
    }
}
