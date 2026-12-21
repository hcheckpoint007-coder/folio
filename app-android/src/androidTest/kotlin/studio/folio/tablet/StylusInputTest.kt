package studio.folio.tablet

import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.Doc
import folio.Kind
import folio.Tool
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** Synthetic pointer streams exercise ownership and durable edits, not device latency. */
class StylusInputTest {
    private class Stream(val activity: FixtureActivity) {
        val page = activity.page
        val x = page.width / 2f
        val y = page.height / 2f
        private val start = SystemClock.uptimeMillis() - 400
        private var time = start
        val pen = 7
        val eraser = 9
        val finger = 2
        val palm = 4
        val barrel = MotionEvent.BUTTON_STYLUS_PRIMARY
        val secondDown = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        val secondUp = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

        fun pause(ms: Long) { time += ms }

        fun send(action: Int, vararg points: Pair<Int, Float>, buttons: Int = 0, flags: Int = 0, dy: Float = 0f) {
            val props = Array(points.size) { index ->
                MotionEvent.PointerProperties().apply {
                    id = points[index].first
                    toolType = if (id == pen) MotionEvent.TOOL_TYPE_STYLUS else if (id == eraser) MotionEvent.TOOL_TYPE_ERASER
                        else MotionEvent.TOOL_TYPE_FINGER
                }
            }
            val coords = Array(points.size) { index ->
                MotionEvent.PointerCoords().apply {
                    x = this@Stream.x + points[index].second
                    y = this@Stream.y + dy
                    touchMajor = if (points[index].first == palm) 800f else 3f
                    pressure = .55f
                }
            }
            time += 10
            val source = if (points.any { it.first == pen || it.first == eraser }) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
            val e = MotionEvent.obtain(start, time, action, points.size, props, coords, 0, buttons,
                1f, 1f, 0, 0, source, flags)
            try {
                if (action == MotionEvent.ACTION_HOVER_MOVE) page.onHoverEvent(e)
                else page.dispatchTouchEvent(e)
            } finally { e.recycle() }
        }
    }

    private fun exercise(block: Stream.() -> Unit) = inPhases(block)
    private fun inPhases(vararg phases: Stream.() -> Unit) {
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            var stream: Stream? = null
            for (phase in phases) {
                // The page holds still until finished ink reaches the dry layer.
                val deadline = SystemClock.uptimeMillis() + 5000
                var ready = stream == null
                while (!ready) {
                    check(SystemClock.uptimeMillis() < deadline) { "Ink was not handed over" }
                    SystemClock.sleep(30)
                    scenario.onActivity { ready = it.page.canChangePaper() }
                }
                scenario.onActivity { a ->
                    val active = stream ?: run {
                        a.doc = Doc()
                        a.page.show(a.doc, 0)
                        Stream(a).also { stream = it }
                    }
                    active.phase()
                }
            }
        }
    }

    @Test fun brushSnapshotAndBarrelRestoreAcrossReleaseAndCancel() = exercise {
        val first = page.settings.preset
        var contacts = 0
        page.onContact = { contacts++ }
        send(MotionEvent.ACTION_DOWN, pen to -112f)
        page.settings.preset = Preset(Tool.PEN, Color.BLUE, 5f)
        send(MotionEvent.ACTION_MOVE, pen to -100f)
        send(MotionEvent.ACTION_MOVE, pen to 0f, buttons = barrel)
        send(MotionEvent.ACTION_MOVE, pen to 90f)
        send(MotionEvent.ACTION_UP, pen to 106f)
        assertEquals(1, contacts)
        assertEquals(2, activity.doc.strokes.size)
        for (s in activity.doc.strokes) assertEquals(first, Preset(s.tool, s.color, s.width))
        send(MotionEvent.ACTION_DOWN, pen to 90f, buttons = barrel)
        send(MotionEvent.ACTION_CANCEL, pen to 90f)
        assertEquals(2, activity.doc.strokes.size)
        send(MotionEvent.ACTION_DOWN, pen to 90f, buttons = barrel)
        send(MotionEvent.ACTION_UP, pen to 90f)
        assertEquals(1, activity.doc.strokes.size)
        send(MotionEvent.ACTION_DOWN, pen to 45f)
        send(MotionEvent.ACTION_UP, pen to 52f)
        assertEquals(Color.BLUE, activity.doc.strokes.last().color)
        assertEquals(Mode.WRITE, page.settings.mode)
    }

    @Test fun palmBeforeAndDuringPenDoesNotStealOwnershipOrPan() = exercise {
        page.settings.finger = true
        val initial = page.visibleBox()
        send(MotionEvent.ACTION_DOWN, palm to -40f)
        send(secondDown, palm to -40f, pen to 0f)
        send(MotionEvent.ACTION_MOVE, palm to -80f, pen to 20f)
        send(secondUp, palm to -80f, pen to 40f)
        send(MotionEvent.ACTION_MOVE, palm to -45f)
        send(MotionEvent.ACTION_MOVE, palm to -25f)
        send(MotionEvent.ACTION_UP, palm to -25f)
        assertEquals(3, activity.doc.strokes.single().samples.size)
        send(MotionEvent.ACTION_DOWN, pen to 0f)
        send(secondDown, pen to 10f, palm to -30f)
        send(MotionEvent.ACTION_MOVE, pen to 20f, palm to -60f)
        send(secondUp, pen to 20f, palm to -60f, flags = MotionEvent.FLAG_CANCELED)
        send(MotionEvent.ACTION_UP, pen to 25f)
        assertEquals(2, activity.doc.strokes.size)
        send(MotionEvent.ACTION_DOWN, pen to 0f)
        send(MotionEvent.ACTION_MOVE, 9 to 20f)
        send(MotionEvent.ACTION_UP, 9 to 35f)
        assertEquals(2, activity.doc.strokes.size)
        send(MotionEvent.ACTION_DOWN, pen to -x-1f)
        send(MotionEvent.ACTION_MOVE, pen to -50f)
        send(MotionEvent.ACTION_MOVE, pen to 50f)
        send(MotionEvent.ACTION_UP, pen to 80f)
        assertEquals(2, activity.doc.strokes.size)
        assertEquals(initial, page.visibleBox())
    }

    @Test fun hoverAllowsScrollAndPinchTracksTheCentroidAcrossResize() = exercise {
        val initial = page.visibleBox()
        send(MotionEvent.ACTION_HOVER_MOVE, pen to 0f)
        send(MotionEvent.ACTION_DOWN, finger to -70f)
        send(MotionEvent.ACTION_MOVE, finger to -60f)
        val moved = page.visibleBox()
        assertTrue(moved.left < initial.left)
        send(secondDown, finger to -60f, 8 to 60f)
        send(MotionEvent.ACTION_MOVE, finger to -120f, 8 to 120f)
        send(secondUp, finger to -120f, 8 to 120f)
        send(MotionEvent.ACTION_UP, finger to -120f)
        val zoomed = page.visibleBox()
        assertEquals(200, page.zoomPercent)
        assertEquals(moved.centerX(), zoomed.centerX(), .001f)
        assertEquals(moved.centerY(), zoomed.centerY(), .001f)
        val w = page.width
        val h = page.height
        page.layout(0, 0, w / 2, h)
        page.layout(0, 0, w, h)
        assertEquals(zoomed.left, page.visibleBox().left, .001f)
        assertEquals(zoomed.top, page.visibleBox().top, .001f)
        assertTrue(activity.doc.strokes.isEmpty())
    }

    @Test fun aHandSettlingBetweenStrokesDoesNotSlideThePage() = inPhases({
        send(MotionEvent.ACTION_DOWN, pen to 0f)
        send(MotionEvent.ACTION_UP, pen to 20f)
    }, {
        val still = page.visibleBox()
        // A light touch outside the 120 ms rejection window, as when a hand comes to rest.
        pause(300)
        send(MotionEvent.ACTION_DOWN, finger to -60f)
        for (d in listOf(-58f, -50f, -44f)) send(MotionEvent.ACTION_MOVE, finger to d)
        send(MotionEvent.ACTION_UP, finger to -44f)
        assertEquals(still, page.visibleBox())
        // A longer scroll starts where it was recognized instead of jumping to catch up.
        val far = 40 * page.resources.displayMetrics.density
        send(MotionEvent.ACTION_DOWN, finger to -100f)
        send(MotionEvent.ACTION_MOVE, finger to -90f)
        send(MotionEvent.ACTION_MOVE, finger to -100f + far)
        val caught = page.visibleBox()
        send(MotionEvent.ACTION_MOVE, finger to -90f + far)
        send(MotionEvent.ACTION_UP, finger to -90f + far)
        assertTrue(caught.left < still.left)
        assertTrue(page.visibleBox().left < caught.left)
        // Two fingers are never mistaken for a resting hand.
        val before = page.visibleBox()
        send(MotionEvent.ACTION_DOWN, finger to -60f)
        send(secondDown, finger to -60f, 8 to 60f)
        send(MotionEvent.ACTION_MOVE, finger to -50f, 8 to 70f)
        assertTrue(page.visibleBox().left < before.left)
        send(secondUp, finger to -50f, 8 to 70f)
        send(MotionEvent.ACTION_UP, finger to -50f)
        // After a pause in writing, one finger scrolls from its first movement again.
        pause(2000)
        val later = page.visibleBox()
        send(MotionEvent.ACTION_DOWN, finger to -60f)
        send(MotionEvent.ACTION_MOVE, finger to -55f)
        send(MotionEvent.ACTION_UP, finger to -55f)
        assertTrue(page.visibleBox().left < later.left)
    })

    private fun Stream.box() = page.visibleBox()
    private fun Stream.penLine(at: Float = 0f, dy: Float = 0f) {
        send(MotionEvent.ACTION_DOWN, pen to at, dy = dy)
        send(MotionEvent.ACTION_MOVE, pen to at + 30f, dy = dy + 12f)
        send(MotionEvent.ACTION_UP, pen to at + 60f, dy = dy)
    }
    private fun Stream.fingerDrag(from: Float, to: Float, dy: Float = 0f) {
        send(MotionEvent.ACTION_DOWN, finger to from, dy = dy)
        for (step in 1..6) send(MotionEvent.ACTION_MOVE, finger to from + (to - from) * step / 6, dy = dy)
        send(MotionEvent.ACTION_UP, finger to to, dy = dy)
    }
    private fun Stream.pixel(offset: Float, dy: Float = 0f): Int {
        val bitmap = createBitmap(page.width, page.height)
        page.draw(Canvas(bitmap))
        return bitmap.getPixel((x + offset).toInt().coerceIn(0, page.width - 1), (y + dy).toInt().coerceIn(0, page.height - 1))
            .also { bitmap.recycle() }
    }

    @Test fun aNoteCannotBeDraggedOffItsPaperAndThePenStillWritesWhereItLooksLikePaper() = exercise {
        val percent = page.zoomPercent
        // Each far drag used to move the whole sheet away and leave a screen that looked like paper.
        for (direction in listOf(1f, -1f)) {
            repeat(3) { pause(2000); fingerDrag(-x * .7f * direction, x * .7f * direction) }
            val view = box()
            assertTrue("The middle of the screen is on the paper", view.centerX() in 0f..PAGE_WIDTH && view.centerY() in 0f..PAGE_HEIGHT)
            assertTrue("At most a dock's width of surround shows", view.left >= -PAGE_WIDTH * .2f - 1 && view.right <= PAGE_WIDTH * 1.2f + 1)
            assertEquals("Zoom is kept", percent, page.zoomPercent)
            val before = activity.doc.strokes.size
            pause(2000)
            penLine()
            assertEquals("The first stroke after the drag is kept", before + 1, activity.doc.strokes.size)
        }
        assertNull("Writing on the paper needs no hint", page.hintShown)
    }

    @Test fun aPenThatStartsOffThePaperLeavesNoMarkAndIsOfferedTheWayBack() = exercise {
        // Pinch out until the sheet is smaller than the screen.
        send(MotionEvent.ACTION_DOWN, finger to -300f)
        send(secondDown, finger to -300f, 5 to 300f)
        for (step in 1..8) send(MotionEvent.ACTION_MOVE, finger to -300f + step * 30f, 5 to 300f - step * 30f)
        send(secondUp, finger to -60f, 5 to 60f)
        send(MotionEvent.ACTION_UP, finger to -60f)
        val view = box()
        assertTrue("The sheet is smaller than the screen", view.width() > PAGE_WIDTH * 1.5f)
        val scale = page.width / view.width()
        val outside = (PAGE_WIDTH - view.left) * scale - x + 40f
        assertTrue("There is screen beside the sheet", x + outside < page.width - 8)
        assertNotEquals("What is not paper does not look like paper", pixel(0f), pixel(outside))
        pause(2000)
        penLine(outside)
        assertEquals("No stroke and no dot at the edge", 0, activity.doc.strokes.size)
        assertEquals("Outside the page  \u00b7  Recenter", page.hintShown)
        penLine(outside + 20f)
        assertEquals("Still nothing drawn", 0, activity.doc.strokes.size)
        // The hint is a button. It brings the sheet back, and the same place then takes ink.
        val target = page.hintTarget
        assertTrue("A fingertip can hit it", target.height() >= 48 * page.resources.displayMetrics.density - 1)
        pause(500)
        send(MotionEvent.ACTION_DOWN, finger to target.centerX() - x, dy = target.centerY() - y)
        send(MotionEvent.ACTION_UP, finger to target.centerX() - x, dy = target.centerY() - y)
        assertNull(page.hintShown)
        assertTrue("The sheet fills the width again", abs(box().width() - PAGE_WIDTH) < 2f)
        pause(2000)
        penLine(outside)
        assertEquals(1, activity.doc.strokes.size)
    }

    @Test fun aHundredTapsLeaveAHundredDotsOnThePageAndAfterReopening() = inPhases({
        PenTrace.start()
        for (n in 0 until 100) {
            val at = (n % 10 - 5) * 44f
            val down = (n / 10 - 5) * 44f
            // Down and up in one place, a few milliseconds apart.
            send(MotionEvent.ACTION_DOWN, pen to at, dy = down)
            send(MotionEvent.ACTION_UP, pen to at, dy = down)
        }
        assertEquals("Every tap is saved", 100, activity.doc.strokes.size)
        assertEquals("No two taps share a stroke", 100, activity.doc.strokes.map { it.id }.toSet().size)
    }, {
        fun dots(): Int {
            val bitmap = createBitmap(page.width, page.height)
            page.draw(Canvas(bitmap))
            val paper = bitmap.getPixel(4, page.height / 2)
            return (0 until 100).count { n ->
                val cx = (x + (n % 10 - 5) * 44f).toInt(); val cy = (y + (n / 10 - 5) * 44f).toInt()
                (-2..2).any { ox -> (-2..2).any { oy -> bitmap.getPixel(cx + ox, cy + oy) != paper } }
            }.also { bitmap.recycle() }
        }
        // Each contact is counted once at every stage between the canvas and the dry page.
        val stages = PenTrace.Stage.entries.drop(1).associateWith { PenTrace.reached(it) }
        val report = PenTrace.report()
        PenTrace.stop()
        println("PEN 100 taps: " + stages.entries.joinToString(" ") { "${it.key.name.lowercase()}=${it.value}" } + " lost=${PenTrace.lost()}")
        for ((stage, n) in stages) assertEquals("Contacts that reached $stage", 100, n)
        assertTrue("No contact was dropped", PenTrace.lost().isEmpty())
        // Positions and pressures are fractions. Past the version line the report holds whole numbers only.
        assertTrue("The report holds no positions", report.lineSequence().drop(1).none { Regex("""\d\.\d""").containsMatchIn(it) })
        assertTrue("The report lists the transitions", report.contains("ACTION_DOWN") && report.contains("ACTION_UP"))
        assertEquals("Every dot is drawn on the page", 100, dots())
        page.show(activity.doc.copy(), 0, force = true)
        assertEquals("Every dot is drawn after the note is opened again", 100, dots())
    })

    @Test fun aSmallHandThatDragsThePageBeforeThePenIsUndoneAndNeverCancelsThePen() = exercise {
        // Scroll down first so there is somewhere to drag back to.
        send(MotionEvent.ACTION_DOWN, finger to 0f, dy = 200f)
        for (step in 1..6) send(MotionEvent.ACTION_MOVE, finger to 0f, dy = 200f - step * 50f)
        send(MotionEvent.ACTION_UP, finger to 0f, dy = -100f)
        val start = box()
        pause(3000)
        // A knuckle too small to be told from a finger lands, slides, and then the pen comes down.
        send(MotionEvent.ACTION_DOWN, finger to 200f, dy = 100f)
        for (step in 1..6) send(MotionEvent.ACTION_MOVE, finger to 200f, dy = 100f + step * 8f)
        assertNotEquals("The slide did move the page", start, box())
        send(secondDown, finger to 200f, pen to -100f, dy = 220f)
        assertEquals("The page is back where the writer left it", start, box())
        send(MotionEvent.ACTION_MOVE, finger to 200f, pen to -60f, dy = 220f)
        // The system later decides the hand was a palm and withdraws it.
        send(MotionEvent.ACTION_POINTER_UP, finger to 200f, pen to -40f, dy = 220f, flags = MotionEvent.FLAG_CANCELED)
        send(MotionEvent.ACTION_MOVE, pen to -20f, dy = 220f)
        send(MotionEvent.ACTION_UP, pen to 0f, dy = 220f)
        assertEquals("The stroke survives the hand", 1, activity.doc.strokes.size)
        assertEquals(start, box())
    }

    @Test fun aFingerThatScrollsThePageKeepsItsScrollWhenThePenLandsUnlessItWasAPalm() = exercise {
        send(MotionEvent.ACTION_DOWN, finger to 0f, dy = 300f)
        for (step in 1..6) send(MotionEvent.ACTION_MOVE, finger to 0f, dy = 300f - step * 60f)
        send(MotionEvent.ACTION_UP, finger to 0f, dy = -60f)
        pause(3000)
        val start = box()
        // A scroll by a contact the system then withdraws as a palm is undone, whatever its length.
        send(MotionEvent.ACTION_DOWN, finger to 200f, dy = 0f)
        for (step in 1..6) send(MotionEvent.ACTION_MOVE, finger to 200f, dy = step * 30f)
        assertNotEquals(start, box())
        send(MotionEvent.ACTION_UP, finger to 200f, dy = 180f, flags = MotionEvent.FLAG_CANCELED)
        assertEquals("A palm's scroll is undone", start, box())
        pause(3000)
        // The same scroll by a finger, far longer than a hand settling, still down when the pen lands.
        send(MotionEvent.ACTION_DOWN, finger to 200f, dy = 0f)
        for (step in 1..6) send(MotionEvent.ACTION_MOVE, finger to 200f, dy = step * 30f)
        val scrolled = box()
        assertNotEquals(start, scrolled)
        send(secondDown, finger to 200f, pen to -100f, dy = 180f)
        assertEquals("The scroll is kept", scrolled, box())
        send(MotionEvent.ACTION_MOVE, finger to 200f, pen to -60f, dy = 180f)
        send(secondUp, finger to 200f, pen to -20f, dy = 180f)
        send(MotionEvent.ACTION_UP, finger to 200f, dy = 180f)
        assertEquals(1, activity.doc.strokes.size)
        assertEquals("And it does not jump while the pen writes", scrolled, box())
    }

    @Test fun theEraserEndOfAPenErasesAndLeavesTheChosenToolAlone() = exercise {
        send(MotionEvent.ACTION_DOWN, pen to -100f)
        send(MotionEvent.ACTION_MOVE, pen to 0f)
        send(MotionEvent.ACTION_UP, pen to 100f)
        assertEquals(1, activity.doc.strokes.size)
        val chosen = page.settings.mode
        pause(600)
        // The other end of the pen reports itself as an eraser. It crosses the stroke.
        send(MotionEvent.ACTION_DOWN, eraser to 0f, dy = -60f)
        send(MotionEvent.ACTION_MOVE, eraser to 0f, dy = 0f)
        send(MotionEvent.ACTION_MOVE, eraser to 0f, dy = 60f)
        send(MotionEvent.ACTION_UP, eraser to 0f, dy = 60f)
        assertEquals("The eraser end removed the stroke", 0, activity.doc.strokes.size)
        assertEquals("The chosen tool is still the pen", chosen, page.settings.mode)
        pause(600)
        send(MotionEvent.ACTION_DOWN, pen to -100f, dy = 120f)
        send(MotionEvent.ACTION_MOVE, pen to 0f, dy = 120f)
        send(MotionEvent.ACTION_UP, pen to 100f, dy = 120f)
        assertEquals("And the pen writes again without choosing anything", 1, activity.doc.strokes.size)
    }

    @Test fun aPenContactAfterOneThatNeverEndedKeepsBothStrokes() = exercise {
        send(MotionEvent.ACTION_DOWN, pen to -200f)
        send(MotionEvent.ACTION_MOVE, pen to -160f, dy = 10f)
        // The same pointer is reported down again without ever going up.
        send(secondDown, finger to 300f, pen to 40f)
        send(MotionEvent.ACTION_MOVE, finger to 300f, pen to 80f, dy = 10f)
        send(secondUp, finger to 300f, pen to 120f)
        send(MotionEvent.ACTION_UP, finger to 300f)
        assertEquals("The unfinished stroke is kept and the new one starts once", 2, activity.doc.strokes.size)
    }

    @Test fun thePanToolAndALockedPageSayWhyThePenDoesNotWriteAndGiveTheWayBack() = exercise {
        page.onWrite = { page.settings.mode = Mode.WRITE; page.readOnly = false }
        page.settings.mode = Mode.PAN
        pause(4000)
        penLine()
        assertEquals(0, activity.doc.strokes.size)
        assertEquals("Pan tool is on  \u00b7  Write", page.hintShown)
        val target = page.hintTarget
        pause(500)
        send(MotionEvent.ACTION_DOWN, finger to target.centerX() - x, dy = target.centerY() - y)
        send(MotionEvent.ACTION_UP, finger to target.centerX() - x, dy = target.centerY() - y)
        assertEquals(Mode.WRITE, page.settings.mode)
        pause(2000)
        penLine()
        assertEquals("The pen writes again", 1, activity.doc.strokes.size)
        // A page that is only for reading says nothing unless its host gives a reason.
        page.readOnly = true
        pause(4000)
        penLine(100f)
        assertNull(page.hintShown)
        page.readOnly = false
        page.lockNote = "Markup is off"
        page.onUnlock = { page.readOnly = false }
        page.readOnly = true
        pause(4000)
        penLine(100f)
        assertEquals("Markup is off  \u00b7  Turn on", page.hintShown)
        assertEquals(1, activity.doc.strokes.size)
    }

    @Test fun switchingToolsInTheMarginKeepsTheRestOfTheStroke() = exercise {
        send(MotionEvent.ACTION_DOWN, pen to 0f)
        send(MotionEvent.ACTION_MOVE, pen to 40f)
        val above = -y - 5f
        send(MotionEvent.ACTION_MOVE, pen to 50f, buttons = barrel, dy = above)
        send(MotionEvent.ACTION_MOVE, pen to 60f, dy = above)
        send(MotionEvent.ACTION_MOVE, pen to 80f)
        send(MotionEvent.ACTION_UP, pen to 120f)
        val last = activity.doc.strokes.last()
        assertTrue(activity.doc.strokes.size >= 1)
        // The part written after returning to the page is stored.
        assertTrue(last.samples.any { it.y > 1f } && last.samples.size >= 2)
    }

    @Test fun penStartsOnTheRulerWhereTheOtherHandIsHoldingIt() = exercise {
        page.settings.mode = Mode.RULER
        val before = page.guideCenter
        send(MotionEvent.ACTION_DOWN, finger to before.x - x, dy = before.y - y)
        send(MotionEvent.ACTION_MOVE, finger to before.x - x, dy = before.y - y + 90f)
        val moved = page.guideCenter
        assertEquals(before.y + 90f, moved.y, 1f)
        send(secondDown, finger to before.x - x, pen to 0f, dy = before.y - y + 90f)
        send(MotionEvent.ACTION_MOVE, finger to before.x - x, pen to 60f, dy = before.y - y + 90f)
        send(secondUp, finger to before.x - x, pen to 90f, dy = before.y - y + 90f)
        send(MotionEvent.ACTION_UP, finger to before.x - x, dy = before.y - y + 90f)
        assertEquals(moved, page.guideCenter)
        assertEquals(1, activity.doc.strokes.size)
    }

    @Test fun darkGridNeverCoversPdfOrRecolorsWhitePaper() = exercise {
        val image = createBitmap(96, 96)
        fun render(kind: Kind) {
            page.show(Doc(kind = kind), 0)
            val c = Canvas(image)
            c.translate(48f - x, 48f - y)
            page.draw(c)
        }
        page.settings.paperTone = PaperTone.DARK
        page.settings.paperRule = PaperRule.GRID
        render(Kind.NOTE)
        assertNotEquals(Color.WHITE, image.getPixel(48, 48))
        render(Kind.PDF)
        for (i in 0..95) assertEquals(Color.WHITE, image.getPixel(i, 48))
        page.settings.night = true
        page.settings.paperTone = PaperTone.WHITE
        page.settings.paperRule = PaperRule.PLAIN
        render(Kind.NOTE)
        assertEquals(Color.WHITE, image.getPixel(48, 48))
        image.recycle()
    }
}
