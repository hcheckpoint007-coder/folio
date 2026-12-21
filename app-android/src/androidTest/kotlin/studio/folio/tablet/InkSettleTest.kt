package studio.folio.tablet

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.Window
import androidx.core.graphics.createBitmap
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** Moving finished ink from the live layer to the page: what is on screen must match a full redraw. */
class InkSettleTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private lateinit var scenario: ActivityScenario<FixtureActivity>
    private lateinit var activity: FixtureActivity
    private val page get() = activity.page
    private val worker = HandlerThread("Window copies").apply { start() }

    @Before fun open() {
        scenario = ActivityScenario.launch(FixtureActivity::class.java)
        scenario.onActivity { activity = it }
        ins.waitForIdleSync()
        SystemClock.sleep(500)
    }
    @After fun close() { scenario.close(); worker.quitSafely() }

    private fun <T> ui(block: () -> T): T {
        var out: Result<T>? = null
        ins.runOnMainSync { out = runCatching(block) }
        return out!!.getOrThrow()
    }
    private fun until(limit: Long, what: String, done: () -> Boolean) {
        val start = SystemClock.uptimeMillis()
        val end = start + limit
        while (!ui(done)) { if (SystemClock.uptimeMillis() > end) fail("Not within $limit ms: $what"); SystemClock.sleep(8) }
        println("INK settle: $what took ${SystemClock.uptimeMillis() - start} ms of $limit")
    }
    private fun settled() {
        until(3000, "ink settles") { page.unsettled == 0 }
        // A hint about a refused contact is on screen for a few seconds and is not ink.
        until(5000, "no hint is showing") { page.hintShown == null }
        // Neither is the dust an eraser leaves for half a second.
        until(3000, "the eraser's effect ends") { !page.erasing }
        SystemClock.sleep(120)
    }
    private fun write(x: Float, y: Float, cancel: Boolean = false) {
        val down = SystemClock.uptimeMillis()
        for (i in 0..6) {
            ui {
                val props = MotionEvent.PointerProperties().apply { id = 3; toolType = MotionEvent.TOOL_TYPE_STYLUS }
                val at = MotionEvent.PointerCoords().apply { this.x = x + i * 11; this.y = y + (i % 3) * 18; pressure = .6f }
                val action = if (i == 0) MotionEvent.ACTION_DOWN else if (i < 6) MotionEvent.ACTION_MOVE
                    else if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
                val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, arrayOf(props), arrayOf(at),
                    0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
                try { page.dispatchTouchEvent(e) } finally { e.recycle() }
            }
            SystemClock.sleep(8)
        }
    }
    private fun screen(): Bitmap {
        val w: Window = activity.window
        val image = createBitmap(w.decorView.width, w.decorView.height)
        val done = CountDownLatch(1)
        var result = -1
        PixelCopy.request(w, image, { result = it; done.countDown() }, Handler(worker.looper))
        assertTrue(done.await(5, TimeUnit.SECONDS)); assertEquals(PixelCopy.SUCCESS, result)
        return image
    }
    private fun different(a: Bitmap, b: Bitmap): Int {
        val x = IntArray(a.width * a.height); val y = IntArray(x.size)
        a.getPixels(x, 0, a.width, 0, 0, a.width, a.height); b.getPixels(y, 0, b.width, 0, 0, b.width, b.height)
        return x.indices.count { i -> listOf(Color.red(x[i]) - Color.red(y[i]), Color.green(x[i]) - Color.green(y[i]),
            Color.blue(x[i]) - Color.blue(y[i])).any { abs(it) > 3 } }
    }
    /** The window now, against the window after every stroke is drawn again from the saved note. */
    private fun matchesFullRedraw(what: String) {
        settled()
        val shown = screen()
        val count = ui { page.redraw(); page.recordings }
        until(1000, "page redraw") { page.recordings > count }
        SystemClock.sleep(120)
        assertEquals("$what differs from a full redraw", 0, different(shown, screen()))
    }

    @Test fun quickStrokesAreSavedAtOnceAndSettleTogetherWithoutRedrawingThePage() {
        val blank = screen()
        val before = ui { page.recordings }
        for (i in 0 until 6) {
            write(200f + i * 90, 300f)
            assertEquals("Each stroke is in the note at pen-up", i + 1, ui { activity.doc.strokes.size })
        }
        assertEquals("Still one run of writing", 6, ui { page.unsettled })
        settled()
        assertEquals("The page itself was not drawn again", before, ui { page.recordings })
        assertTrue(different(blank, screen()) > 400)
        matchesFullRedraw("Settled ink")
    }

    @Test fun undoEraseZoomSelectionAndPaperSeeEveryStroke() {
        val blank = screen()
        write(260f, 300f)
        ui { activity.doc = activity.doc.copy(strokes = emptyList()); page.show(activity.doc, 0) }
        until(WRITING_PAUSE - 60, "undo settles at once") { page.unsettled == 0 }
        SystemClock.sleep(120)
        assertEquals("An undone stroke leaves nothing behind", 0, different(blank, screen()))

        write(260f, 300f); write(420f, 300f)
        ui { page.selected = activity.doc.strokes.map { it.id }.toSet() }
        until(WRITING_PAUSE - 60, "selection settles at once") { page.unsettled == 0 }
        matchesFullRedraw("Selected ink")
        ui { page.selected = emptySet() }

        write(600f, 300f)
        ui { page.settings.mode = Mode.ERASE }
        write(600f, 300f)
        until(WRITING_PAUSE - 60, "erasing settles at once") { page.unsettled == 0 }
        matchesFullRedraw("Erased page")
        ui { page.settings.mode = Mode.WRITE }

        write(260f, 520f)
        val percent = ui { page.zoomPercent }
        assertTrue("A command straight after a stroke is not dropped", ui { page.execute(PageAction.ZOOM_IN) })
        until(WRITING_PAUSE - 60, "zoom follows at once") { page.unsettled == 0 && page.zoomPercent > percent }
        write(420f, 520f)
        matchesFullRedraw("Zoomed ink")

        write(500f, 420f)
        ui { page.settings.paperTone = PaperTone.DARK; page.redraw() }
        matchesFullRedraw("Dark paper")
    }

    @Test fun highlighterLongRunsCancelledAndOffscreenStrokes() {
        ui { page.settings.preset = page.settings.preset.copy(tool = Tool.HIGHLIGHTER, width = 18f) }
        write(260f, 300f)
        until(WRITING_PAUSE - 60, "a highlighter settles at once") { page.unsettled == 0 }
        ui { page.settings.preset = page.settings.preset.copy(tool = Tool.FOUNTAIN, width = 2.4f) }
        write(260f, 300f)
        matchesFullRedraw("Pen over highlighter")

        val saved = ui { activity.doc.strokes.size }
        write(500f, 300f, cancel = true)
        assertEquals(saved, ui { activity.doc.strokes.size })
        matchesFullRedraw("A cancelled stroke")

        write(-400f, 300f); write(260f, 560f)
        matchesFullRedraw("A stroke outside the window")

        for (i in 0 until 26) write(180f + (i % 13) * 60, 640f + (i / 13) * 70)
        // Part of the run has moved to the page long before the ordinary pause could have done
        // it. The live layer reports a part only between two strokes, so allow it one more gap.
        until(200, "a long run is handed over in parts") { page.unsettled < 26 }
        matchesFullRedraw("A long run")
    }

    @Test fun anIdlePageRequestsNoFrames() {
        write(260f, 300f); settled()
        // AndroidX tidies its live layer about half a second after it hands strokes over, and that
        // can cost the window one more frame. Idle starts after it.
        val handed = SystemClock.uptimeMillis()
        val early = java.util.concurrent.CopyOnWriteArrayList<Long>()
        val frames = AtomicInteger()
        val listener = Window.OnFrameMetricsAvailableListener { _, _, _ ->
            val at = SystemClock.uptimeMillis() - handed
            if (at < 900) early.add(at) else frames.incrementAndGet()
        }
        ui { activity.window.addOnFrameMetricsAvailableListener(listener, Handler(worker.looper)) }
        SystemClock.sleep(900 + 1200)
        ui { activity.window.removeOnFrameMetricsAvailableListener(listener) }
        println("INK idle: frames in the 0.9 s after the page took the stroke at $early ms, then ${frames.get()} in 1.2 s")
        assertTrue("At most the one tidying frame after a hand-over (${early.size})", early.size <= 2)
        assertEquals("Frames drawn with nothing changing", 0, frames.get())
    }

    @Test fun leavingStraightAfterWritingKeepsTheInk() {
        val blank = screen()
        write(260f, 300f); write(420f, 300f)
        scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(0, ui { page.unsettled })
        scenario.moveToState(Lifecycle.State.RESUMED)
        SystemClock.sleep(600)
        assertEquals(2, ui { activity.doc.strokes.size })
        assertTrue(different(blank, screen()) > 100)
        matchesFullRedraw("Ink after coming back")
    }
}
