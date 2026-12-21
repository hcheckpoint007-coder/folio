package studio.folio.tablet

import android.app.UiAutomation
import android.content.Intent
import android.graphics.Color
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.MotionEvent
import android.view.Window
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.*
import org.junit.Assert.*
import org.junit.Test

/** F5: 200 pages in one scroll. It only reads: the document, its pages and its ink are the same afterwards. */
class ContinuousViewTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    private fun waitFor(scenario: ActivityScenario<DeskFixtureActivity>, what: String, condition: (DeskFixtureActivity) -> Boolean) {
        repeat(400) { instrumentation.waitForIdleSync(); var ok = false; scenario.onActivity { ok = condition(it) }; if (ok) return; SystemClock.sleep(50) }
        throw AssertionError("Not reached: $what")
    }
    /** 60 strokes a page, like a page of handwriting; page n has its first stroke n points from the left. */
    private fun notebook(pages: Int, each: Int = 60) = Doc(id = "long", title = "Long notebook", pages = pages, strokes = (0 until pages).flatMap { p ->
        (0 until each).map { i -> Stroke(id = "p$p-$i", page = p, order = (p * each + i).toLong(), samples = (0..11).map { k ->
            Sample(60f + (i % 10) * 64 + k * 4f, 90f + (i / 10) * 140 + (if (k % 2 == 0) 0f else 26f), k * 8L) }) } })
    private fun open(pages: Int, at: Int, run: (ActivityScenario<DeskFixtureActivity>, Doc) -> Unit) {
        ActivityScenario.launch<DeskFixtureActivity>(Intent(context, DeskFixtureActivity::class.java).putExtra("fixture", uid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            waitFor(scenario, "the page") { it.pageReady }
            var saved = Doc()
            scenario.onActivity { a -> saved = a.store.save(notebook(pages)).doc; a.open(saved, target = at) }
            waitFor(scenario, "page ${at + 1}") { it.doc.id == "long" && it.page == at && it.pageReady }
            scenario.onActivity { it.continuousView() }
            waitFor(scenario, "the pages on screen") { a -> a.pageList?.let { l -> l.childCount > 0 && l.drawn >= l.childCount } == true }
            run(scenario, saved)
        }
    }
    private fun unchanged(scenario: ActivityScenario<DeskFixtureActivity>, saved: Doc) = scenario.onActivity { a ->
        assertEquals("the document is the same", saved, a.store.get("long")); assertEquals("no revision was made", 1, a.store.history("long").size) }

    @Test fun twoHundredPagesScrollWithAFewViewsAndBoundedMemory() = open(200, at = 100) { scenario, saved ->
        val thread = HandlerThread("frames").apply { start() }
        // Folio's own work (the UI thread) apart from the painting, which an emulator without a GPU does on the CPU.
        fun recorder(into: MutableList<Pair<Double, Double>>) = Window.OnFrameMetricsAvailableListener { _, m, _ -> FrameMetrics(m).let { f ->
            if (f.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 0L) into += listOf(FrameMetrics.INPUT_HANDLING_DURATION, FrameMetrics.ANIMATION_DURATION,
                FrameMetrics.LAYOUT_MEASURE_DURATION, FrameMetrics.DRAW_DURATION).sumOf { f.getMetric(it) } / 1e6 to f.getMetric(FrameMetrics.TOTAL_DURATION) / 1e6 } }
        fun line(of: List<Pair<Double, Double>>): String { fun q(v: List<Double>, p: Double) = v.sorted().let { if (it.isEmpty()) -1.0 else it[((it.size - 1) * p).toInt()] }
            return "n=${of.size} " + listOf("own" to of.map { it.first }, "total" to of.map { it.second }).joinToString(" ") { (n, v) -> "$n p50=%.1f p90=%.1f p99=%.1f max=%.1f".format(q(v, .5), q(v, .9), q(v, .99), q(v, 1.0)) } }
        val frames = java.util.Collections.synchronizedList(ArrayList<Pair<Double, Double>>())
        val listener = recorder(frames)
        var most = 0; var held = 0; var budget = 0; var window: Window? = null
        fun look(a: DeskFixtureActivity) { val l = a.pageList!!; most = maxOf(most, l.childCount); held = maxOf(held, l.heldBytes); budget = l.budget }
        scenario.onActivity { a -> assertEquals("it starts where the reader was", 100, a.pageList!!.firstVisiblePosition); look(a); window = a.pageList!!.panel!!.window }
        // The pictures are ready; wait for the frame that shows them.
        val shown = SystemClock.uptimeMillis() + 10_000
        while (darkPixels() <= 500) { assertTrue("ink is on screen", SystemClock.uptimeMillis() < shown); SystemClock.sleep(50) }
        Runtime.getRuntime().gc(); SystemClock.sleep(500)
        val before = Debug.getPss()
        window!!.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
        repeat(6) { n ->
            scenario.onActivity { it.pageList!!.fling(if (n % 2 == 0) 9000 else -9000) }
            settle(scenario) { a -> look(a); a.pageList!! }
        }
        window!!.removeOnFrameMetricsAvailableListener(listener)
        // The control: the same window size and flings, over blank rows of the same height.
        val blank = java.util.Collections.synchronizedList(ArrayList<Pair<Double, Double>>()); val other = recorder(blank)
        var plain: android.widget.ListView? = null; var dialog: android.app.Dialog? = null
        scenario.onActivity { a ->
            val height = a.pageList!!.getChildAt(0).height
            plain = android.widget.ListView(a).apply { divider = null; adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = 200; override fun getItem(p: Int) = p; override fun getItemId(p: Int) = p.toLong()
                override fun getView(p: Int, v: android.view.View?, g: android.view.ViewGroup) = (v ?: android.view.View(a)).apply { layoutParams = android.widget.AbsListView.LayoutParams(-1, height); setBackgroundColor(if (p % 2 == 0) -1 else -0x111112) } } }
            dialog = a.surfacePanel(plain!!, false).also { d -> d.show(); d.window!!.addOnFrameMetricsAvailableListener(other, Handler(thread.looper)) }
        }
        waitFor(scenario, "the blank list") { plain!!.childCount > 0 && dialog!!.window!!.decorView.hasWindowFocus() }
        repeat(6) { n -> scenario.onActivity { plain!!.fling(if (n % 2 == 0) 9000 else -9000) }; settle(scenario) { plain!! } }
        scenario.onActivity { dialog!!.window!!.removeOnFrameMetricsAvailableListener(other); dialog!!.dismiss() }
        for (p in 0 until 200 step 2) { scenario.onActivity { it.pageList!!.setSelection(p); look(it) }; SystemClock.sleep(30) }
        scenario.onActivity { it.pageList!!.setSelection(199) }
        waitFor(scenario, "the last page") { a -> a.pageList!!.lastVisiblePosition == 199 }
        Runtime.getRuntime().gc(); SystemClock.sleep(500)
        val after = Debug.getPss(); thread.quitSafely()
        val own = frames.map { it.first }.sorted()
        println("CONTINUOUS pages=200 strokes=${saved.strokes.size} mostPagesAsViews=$most picturesMB=${held / 1048576} budgetMB=${budget / 1048576} " +
            "pssMB before=${before / 1024} after=${after / 1024}\nCONTINUOUS frames ms: ${line(frames.toList())}\nCONTINUOUS blank-list control ms: ${line(blank.toList())}")
        assertTrue("only pages near the screen are views: $most", most <= 6)
        assertTrue("pictures stay within their budget: $held of $budget", held <= budget)
        assertTrue("memory does not grow with the document: $before to $after KB", after - before < 150 * 1024)
        assertTrue("frames were measured", own.size > 50 && blank.size > 50)
        assertTrue("Folio's own work fits in a 60 Hz frame nine times in ten: ${own[own.size * 9 / 10]} ms", own[own.size * 9 / 10] < 16.0)
        unchanged(scenario, saved)
    }

    @Test fun aPenDragAcrossAGapWritesNothingAndOpensThePageItTouched() = open(12, at = 3) { scenario, saved ->
        var down = -1
        scenario.onActivity { a ->
            val l = a.pageList!!; val scrolled = l.getChildAt(0).top; val t = SystemClock.uptimeMillis()
            down = l.pointToPosition(l.width / 2, l.height / 3)
            fun pen(action: Int, y: Float, at: Long) = MotionEvent.obtain(t, at, action, 1, arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }),
                arrayOf(MotionEvent.PointerCoords().apply { x = l.width / 2f; this.y = y; pressure = .6f }), 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_STYLUS, 0).let { l.dispatchTouchEvent(it); it.recycle() }
            pen(MotionEvent.ACTION_DOWN, l.height / 3f, t)
            for (n in 1..10) pen(MotionEvent.ACTION_MOVE, l.height / 3f + l.height * .06f * n, t + n * 8)
            assertEquals("the pen does not scroll", scrolled, l.getChildAt(0).top)
            pen(MotionEvent.ACTION_UP, l.height * .93f, t + 90)
        }
        waitFor(scenario, "the page the pen touched") { it.pageList == null && it.page == down && it.pageReady }
        unchanged(scenario, saved)
    }

    @Test fun aTouchedPageIsTheSameSheetEvenAfterAnotherDeviceAddedAPage() = open(12, at = 5) { scenario, _ ->
        scenario.onActivity { a ->
            val next = a.store.changePages(a.doc, PageEdit.INSERT, 0, 0)
            a.store.save(next, a.store.get("long")!!); a.refresh()
        }
        waitFor(scenario, "the change has arrived") { it.doc.pages == 13 && it.pageList != null }
        scenario.onActivity { a -> val l = a.pageList!!; assertEquals(5, l.firstVisiblePosition); l.performItemClick(l.getChildAt(0), 5, 5) }
        waitFor(scenario, "the same sheet, now one later") { it.pageList == null && it.page == 6 }
    }

    /** Returns once a fling has moved the list and come to rest. */
    private fun settle(scenario: ActivityScenario<DeskFixtureActivity>, list: (DeskFixtureActivity) -> android.widget.ListView) {
        var last = -1 to 0; var still = 0
        repeat(200) {
            SystemClock.sleep(50)
            var now = -1 to 0
            scenario.onActivity { a -> list(a).let { now = it.firstVisiblePosition to (it.getChildAt(0)?.top ?: 0) } }
            still = if (now == last) still + 1 else 0; last = now
            if (still >= 3) return
        }
        throw AssertionError("The list never came to rest")
    }

    private fun darkPixels(): Int { val b = automation.takeScreenshot(); var n = 0
        for (y in b.height / 4 until b.height step 6) for (x in 0 until b.width step 6) if (Color.luminance(b.getPixel(x, y)) < .2f) n++
        return n }
}
