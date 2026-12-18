package studio.folio.tablet

import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.uid
import org.junit.Assert.*
import org.junit.Test

/**
 * Cases from the pen reliability brief that the other tests do not reach: the eraser end of a pen,
 * a sync arriving mid-stroke, the window leaving mid-stroke, and diagnostics that add up.
 * Events go through the whole window, as a real pen's do. They prove routing and saving, not latency.
 */
class PenReliabilityTest {
    private val ins = InstrumentationRegistry.getInstrumentation()

    private fun launch(body: (ActivityScenario<DeskFixtureActivity>) -> Unit) {
        val intent = Intent(ins.targetContext, DeskFixtureActivity::class.java)
            .putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // A pen left down by an earlier test would make the system refuse every new contact.
        finishContact(1f, 1f, SystemClock.uptimeMillis(), required = false)
        ActivityScenario.launch<DeskFixtureActivity>(intent).use { run ->
            waitFor(run) { pageReady && sheet.isLaidOut && shelf?.isLaidOut == true }
            body(run)
        }
    }

    private fun waitFor(run: ActivityScenario<DeskFixtureActivity>, what: String = "editor", ok: MainActivity.() -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            ins.waitForIdleSync()
            run.onActivity { ready = it.ok() }
            if (ready) return
            SystemClock.sleep(60)
        }
        var state = ""
        run.onActivity { state = "strokes ${it.doc.strokes.size}, input ${it.sheet.inputActive}, unsettled ${it.sheet.unsettled}" }
        fail("Timed out waiting for $what ($state)\n${PenTrace.report()}")
    }

    private fun centre(v: View): Pair<Float, Float> {
        val a = IntArray(2).also(v::getLocationOnScreen)
        return a[0] + v.width / 2f to a[1] + v.height / 2f
    }

    /** One contact. `finish` false leaves it down. */
    private fun contact(x: Float, y: Float, dx: Float = 80f, tool: Int = MotionEvent.TOOL_TYPE_STYLUS,
                        steps: Int = 8, finish: Boolean = true, startAt: Long = SystemClock.uptimeMillis()): Long {
        val property = MotionEvent.PointerProperties().apply { id = 1; toolType = tool }
        val last = if (finish) steps else steps - 1
        for (n in 0..last) {
            val point = MotionEvent.PointerCoords().apply {
                this.x = x + dx * n / steps; this.y = y + 6f * (n % 2); pressure = .6f
            }
            val action = when (n) { 0 -> MotionEvent.ACTION_DOWN; steps -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val e = MotionEvent.obtain(startAt, SystemClock.uptimeMillis(), action, 1, arrayOf(property), arrayOf(point),
                0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_STYLUS, 0)
            try { assertTrue("event $n of $last (${MotionEvent.actionToString(action)}) at ${point.x},${point.y} refused",
                ins.uiAutomation.injectInputEvent(e, true)) } finally { e.recycle() }
            SystemClock.sleep(10)
        }
        return startAt
    }

    private fun finishContact(x: Float, y: Float, startAt: Long, tool: Int = MotionEvent.TOOL_TYPE_STYLUS, required: Boolean = true) {
        val property = MotionEvent.PointerProperties().apply { id = 1; toolType = tool }
        val point = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = .6f }
        val e = MotionEvent.obtain(startAt, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, 1, arrayOf(property), arrayOf(point),
            0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_STYLUS, 0)
        try {
            val taken = ins.uiAutomation.injectInputEvent(e, true)
            if (required) assertTrue("pen up refused", taken)
        } finally { e.recycle() }
    }

    private fun described(root: View, label: String): View? {
        if (root.contentDescription == label && root.isShown) return root
        if (root is android.view.ViewGroup) for (i in 0 until root.childCount) described(root.getChildAt(i), label)?.let { return it }
        return null
    }

    private fun pageCentre(run: ActivityScenario<DeskFixtureActivity>): Pair<Float, Float> {
        lateinit var at: Pair<Float, Float>
        run.onActivity { at = centre(it.sheet) }
        return at
    }

    @Test fun theEraserEndOfThePenErasesAndOneUndoBringsTheInkBack() = launch { run ->
        val (x, y) = pageCentre(run)
        contact(x - 40, y)
        waitFor(run, "saved stroke") { doc.strokes.size == 1 && !sheet.inputActive }
        contact(x - 60, y - 2, dx = 120f, tool = MotionEvent.TOOL_TYPE_ERASER)
        waitFor(run, "erased") { doc.strokes.isEmpty() }
        run.onActivity { it.undo() }
        waitFor(run, "undo") { doc.strokes.size == 1 }
    }

    @Test fun aChangeFromAnotherDeviceWaitsForTheStrokeInProgressAndBothAreKept() = launch { run ->
        val (x, y) = pageCentre(run)
        contact(x - 100, y - 60)
        waitFor(run, "first stroke") { doc.strokes.size == 1 && !sheet.inputActive }
        // The pen goes down and stays down.
        val started = contact(x - 40, y, finish = false)
        var before: InkPage? = null
        run.onActivity { a ->
            assertTrue("a contact is in progress", a.sheet.inputActive)
            before = a.sheet
            // Another device renames the note: saved straight into the store, as a sync would.
            a.store.save(a.doc.copy(title = "Renamed on the Mac"), a.doc)
            a.refresh()
        }
        SystemClock.sleep(600)
        run.onActivity { a ->
            assertSame("the page is not replaced under the pen", before, a.sheet)
            assertTrue("the contact is still being written", a.sheet.inputActive)
        }
        finishContact(x + 40, y, started)
        waitFor(run, "both changes") {
            !sheet.inputActive && doc.title == "Renamed on the Mac" && doc.strokes.size == 2
        }
        run.onActivity { a -> assertEquals(2, a.store.get(a.doc.id)!!.strokes.size) }
    }

    @Test fun leavingTheAppMidStrokeLeavesNoStaleStateAndTheNextStrokeIsSavedOnce() = launch { run ->
        PenTrace.start()
        val (x, y) = pageCentre(run)
        val started = contact(x - 40, y, finish = false)
        run.moveToState(Lifecycle.State.CREATED)
        // The pen lifts while the app is away; the system may already have cancelled the stream.
        finishContact(x + 40, y, started, required = false)
        run.moveToState(Lifecycle.State.RESUMED)
        waitFor(run, "resumed") { pageReady && sheet.isLaidOut && !sheet.inputActive }
        var after = 0
        run.onActivity { after = it.doc.strokes.size }
        // What the pen had written before the app left is kept, once.
        assertEquals("the interrupted stroke is kept\n${PenTrace.report()}", 1, after)
        val (x2, y2) = pageCentre(run)
        contact(x2 - 40, y2 + 80)
        waitFor(run, "next stroke") { doc.strokes.size == after + 1 && !sheet.inputActive }
        PenTrace.stop()
    }

    @Test fun theCountsAddUpForStrokesOnThePageAndAContactOnAControl() = launch { run ->
        PenTrace.start()
        val (x, y) = pageCentre(run)
        repeat(20) { n -> contact(x - 300 + (n % 5) * 120f, y - 160 + (n / 5) * 70f) }
        lateinit var undo: Pair<Float, Float>
        run.onActivity { a -> undo = centre(described(a.shelf!!, "Redo") ?: described(a.bar, "Redo")!!) }
        contact(undo.first, undo.second, dx = 0f, steps = 2)
        waitFor(run, "20 strokes on the page") { doc.strokes.size == 20 && !sheet.inputActive && sheet.unsettled == 0 }
        SystemClock.sleep(400)
        val reached = PenTrace.Stage.entries.associateWith { PenTrace.reached(it) }
        PenTrace.stop()
        val summary = reached.entries.joinToString { "${it.key} ${it.value}" } + " lost ${PenTrace.lost()}"
        assertEquals(summary, 21, reached[PenTrace.Stage.WINDOW])
        assertEquals(summary, 20, reached[PenTrace.Stage.CANVAS])
        assertEquals(summary, 20, reached[PenTrace.Stage.ACCEPTED])
        assertEquals(summary, 20, reached[PenTrace.Stage.COMMITTED])
        assertEquals(summary, 20, reached[PenTrace.Stage.DRY])
        assertTrue(summary, PenTrace.lost().isEmpty())
    }

    private fun fingerDrag(x0: Float, y0: Float, x1: Float, y1: Float) {
        val start = SystemClock.uptimeMillis()
        val property = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        for (n in 0..10) {
            val point = MotionEvent.PointerCoords().apply { x = x0 + (x1 - x0) * n / 10; y = y0 + (y1 - y0) * n / 10; pressure = 1f; touchMajor = 10f }
            val action = when (n) { 0 -> MotionEvent.ACTION_DOWN; 10 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val e = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 1, arrayOf(property), arrayOf(point),
                0, 0, 1f, 1f, 2, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { ins.uiAutomation.injectInputEvent(e, true) } finally { e.recycle() }
            SystemClock.sleep(16)
        }
    }

    /** The owner's report: writing that goes missing now and then. Far pans, then words all over, many times. */
    @Test fun afterFarPansEveryWordWrittenAnywhereOnThePaperIsKept() = launch { run ->
        PenTrace.start()
        lateinit var size: Pair<Int, Int>
        run.onActivity { size = it.window.decorView.width to it.window.decorView.height }
        val (w, h) = size
        val spots = listOf(w * .46f to h * .47f, w * .07f to h * .25f, w * .72f to h * .25f, w * .46f to h * .16f, w * .46f to h * .68f)
        for (round in 1..8) {
            run.onActivity { a -> a.open(a.blankNote().doc) }
            waitFor(run, "fresh note $round") { doc.strokes.isEmpty() && pageReady && sheet.isLaidOut && !sheet.inputActive }
            repeat(6) { fingerDrag(w * .78f, h * .58f, w * .16f, h * .08f) }
            SystemClock.sleep(300)
            var expected = 0
            for ((x, y) in spots) {
                var onPaper = false
                run.onActivity { a ->
                    val at = IntArray(2).also(a.sheet::getLocationOnScreen)
                    val box = a.sheet.visibleBox()
                    val scale = a.sheet.width / box.width()
                    val px = box.left + (x - at[0]) / scale; val py = box.top + (y - at[1]) / scale
                    onPaper = px in 2f..(PAGE_WIDTH - 2f) && py in 2f..(a.pageHeight - 30f)
                }
                if (!onPaper) continue
                contact(x, y, dx = 120f, steps = 16)
                expected++
                SystemClock.sleep(80)
            }
            waitFor(run, "round $round: $expected words") { doc.strokes.size == expected && !sheet.inputActive && sheet.unsettled == 0 }
        }
        val lost = PenTrace.lost()
        PenTrace.stop()
        assertTrue("lost: $lost", lost.isEmpty())
    }

    private fun onPaper(run: ActivityScenario<DeskFixtureActivity>, x: Float, y: Float): Boolean {
        var inside = false
        run.onActivity { a ->
            val at = IntArray(2).also(a.sheet::getLocationOnScreen)
            val box = a.sheet.visibleBox()
            val scale = a.sheet.width / box.width()
            val px = box.left + (x - at[0]) / scale; val py = box.top + (y - at[1]) / scale
            inside = px in 4f..(PAGE_WIDTH - 4f) && py in 4f..(a.pageHeight - 4f)
        }
        return inside
    }

    /** Review finding: a pen that landed on the "Outside the page · Recenter" pill recentered instead of writing. */
    @Test fun aPenOnTheOffPageHintWritesInsteadOfRecentering() = launch { run ->
        lateinit var size: Pair<Int, Int>
        run.onActivity { size = it.window.decorView.width to it.window.decorView.height }
        val (w, h) = size
        var off: Pair<Float, Float>? = null
        for (attempt in 1..6) {
            fingerDrag(w * .8f, h * .55f, w * .35f, h * .55f)
            SystemClock.sleep(200)
            off = listOf(w * .97f to h * .5f, w * .93f to h * .55f).firstOrNull { (x, y) -> !onPaper(run, x, y) }
            if (off != null) break
        }
        val (ox, oy) = requireNotNull(off) { "could not uncover the margin" }
        contact(ox, oy, dx = 10f, steps = 3)
        lateinit var pill: android.graphics.RectF
        waitFor(run, "the hint") { sheet.hintShown != null }
        run.onActivity { a ->
            val at = IntArray(2).also(a.sheet::getLocationOnScreen)
            pill = a.sheet.hintTarget.apply { offset(at[0].toFloat(), at[1].toFloat()) }
        }
        assertTrue("the pill is over the paper", onPaper(run, pill.centerX(), pill.centerY()))
        var before = android.graphics.RectF()
        run.onActivity { before = it.sheet.visibleBox() }
        contact(pill.centerX() - 30f, pill.centerY(), dx = 60f, steps = 10)
        waitFor(run, "the stroke on the pill") { doc.strokes.size == 1 && !sheet.inputActive }
        run.onActivity { assertEquals("the page did not recenter", before, it.sheet.visibleBox()) }
    }

    /** Review finding: a finger beside the focus strip ended the stroke being written in the strip. */
    @Test fun aFingerBesideTheFocusStripDoesNotEndItsStroke() = launch { run ->
        run.onActivity { it.openFocusStrip() }
        waitFor(run, "strip") { focusStrip?.isLaidOut == true }
        lateinit var strip: Pair<Float, Float>
        run.onActivity { a -> strip = centre(a.focusStrip!!) }
        val started = contact(strip.first - 200f, strip.second, dx = 120f, finish = false)
        run.onActivity { a ->
            // What the page receives when a finger touches it beside the strip: its own new stream.
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
            val c = arrayOf(MotionEvent.PointerCoords().apply { x = 200f; y = 200f; touchMajor = 20f })
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
                val e = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), action, 1, props, c, 0, 0, 1f, 1f, 0, 0,
                    InputDevice.SOURCE_TOUCHSCREEN, 0)
                a.sheet.dispatchTouchEvent(e); e.recycle()
            }
        }
        finishContact(strip.first - 60f, strip.second, started)
        waitFor(run, "the strip's stroke") { doc.strokes.size == 1 && !sheet.inputActive }
        run.onActivity { it.closeFocusStrip() }
    }

    /** Review finding: a rebuild during a stroke saved it against the old copy and undid the change. */
    @Test fun aChangeThatRebuildsThePageMidStrokeKeepsBothTheChangeAndTheStroke() = launch { run ->
        val (x, y) = pageCentre(run)
        contact(x - 40, y, finish = false)
        var pages = 0
        run.onActivity { a ->
            pages = a.doc.pages
            a.edit(a.doc.copy(title = "Changed while writing", pages = a.doc.pages + 1))
        }
        finishContact(x + 40, y, SystemClock.uptimeMillis(), required = false)
        waitFor(run, "change and stroke") { doc.title == "Changed while writing" && doc.pages == pages + 1 && doc.strokes.size == 1 }
        SystemClock.sleep(500)
        run.onActivity { a ->
            assertEquals("Changed while writing", a.doc.title)
            assertEquals("the stroke is saved once", 1, a.store.get(a.doc.id)!!.strokes.size)
        }
    }
}
