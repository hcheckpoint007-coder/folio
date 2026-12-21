package studio.folio.tablet

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.Doc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The longest a finished stroke may stay unseen. Shorter than WRITING_PAUSE, after which the page shows it anyway. */
private const val UNSEEN = WRITING_PAUSE - 70

/**
 * Looks at the composed screen, which includes the low-latency ink surface, while the pen is still
 * down, at the lift and through the move to the page. A saved stroke alone cannot show that.
 */
class LiveInkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun ActivityScenario<FixtureActivity>.pen(down: Long, action: Int, x: Float, y: Float) = onActivity { a ->
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = .7f })
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, props, coords, 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_STYLUS, 0)
        try { a.page.dispatchTouchEvent(e) } finally { e.recycle() }
    }

    /** Dark pixels in a band of the screen. Ink is the only dark thing on the blank fixture page. */
    private fun ink(left: Int, top: Int, right: Int, bottom: Int): Int {
        val shot: Bitmap = instrumentation.uiAutomation.takeScreenshot()
        var n = 0
        for (y in top until bottom step 2) for (x in left until right step 2) {
            val c = shot.getPixel(x.coerceIn(0, shot.width - 1), y.coerceIn(0, shot.height - 1))
            if (Color.red(c) + Color.green(c) + Color.blue(c) < 300) n++
        }
        shot.recycle()
        return n
    }

    @Test fun inkIsOnScreenWhileThePenIsDownAtTheLiftAndAfterItMovesToThePage() {
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            instrumentation.waitForIdleSync()
            val at = IntArray(2); var w = 0; var h = 0
            scenario.onActivity { a ->
                a.doc = Doc(); a.page.show(a.doc, 0)
                a.page.getLocationOnScreen(at); w = a.page.width; h = a.page.height
            }
            SystemClock.sleep(700)
            val y = h * .5f
            val box = intArrayOf(at[0] + (w * .2f).toInt(), at[1] + (y - 60).toInt(), at[0] + (w * .8f).toInt(), at[1] + (y + 60).toInt())
            fun seen() = ink(box[0], box[1], box[2], box[3])
            val blank = seen()
            val down = SystemClock.uptimeMillis()
            scenario.pen(down, MotionEvent.ACTION_DOWN, w * .25f, y)
            for (step in 1..20) { scenario.pen(down, MotionEvent.ACTION_MOVE, w * .25f + w * .5f * step / 20, y + (step % 2) * 20f); SystemClock.sleep(8) }
            SystemClock.sleep(250)
            val whileDown = seen()
            var saved = -1
            scenario.onActivity { saved = it.doc.strokes.size }
            scenario.pen(down, MotionEvent.ACTION_UP, w * .75f, y)
            val samples = ArrayList<Pair<Long, Int>>()
            val lifted = SystemClock.uptimeMillis()
            // Through the pause and the move from the live layer to the page.
            while (SystemClock.uptimeMillis() - lifted < 1400) samples.add(SystemClock.uptimeMillis() - lifted to seen())
            var after = -1; var held = -1
            scenario.onActivity { after = it.doc.strokes.size; held = it.page.unsettled }
            val least = samples.minOf { it.second }; val most = samples.maxOf { it.second }
            println("INK blank=$blank whileDown=$whileDown afterLift least=$least most=$most last=${samples.last().second} " +
                "shots=${samples.size} savedBeforeLift=$saved savedAfter=$after stillOnLiveLayer=$held")
            assertEquals("Nothing dark before writing", 0, blank)
            assertTrue("Ink shows while the pen is still down ($whileDown)", whileDown > 200)
            assertEquals("The stroke is saved at the lift", 1, after)
            assertTrue("Ink never disappears between the live layer and the page ($least of $whileDown)", least > whileDown * .7f)
            assertTrue("Ink is never drawn twice as heavy ($most of $whileDown)", most < whileDown * 1.5f)
            assertEquals("The live layer has let go", 0, held)
        }
    }

    /** How much ink colour is on screen in a band. Drawing a see-through stroke twice shows here. */
    private fun weight(left: Int, top: Int, right: Int, bottom: Int): Long {
        val shot: Bitmap = instrumentation.uiAutomation.takeScreenshot()
        var n = 0L
        for (y in top until bottom step 2) for (x in left until right step 2) {
            val c = shot.getPixel(x.coerceIn(0, shot.width - 1), y.coerceIn(0, shot.height - 1))
            n += 765 - Color.red(c) - Color.green(c) - Color.blue(c)
        }
        shot.recycle()
        return n
    }

    @Test fun aSeeThroughPencilIsNeverDrawnTwiceOrDroppedWhileItMovesToThePage() {
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            instrumentation.waitForIdleSync()
            val at = IntArray(2); var w = 0; var h = 0
            scenario.onActivity { a ->
                a.doc = Doc(); a.page.show(a.doc, 0)
                a.page.settings.preset = Preset(folio.Tool.PENCIL, 0x8024599a.toInt(), 14f)
                a.page.getLocationOnScreen(at); w = a.page.width; h = a.page.height
            }
            SystemClock.sleep(700)
            val y = h * .5f
            val box = intArrayOf(at[0] + (w * .2f).toInt(), at[1] + (y - 80).toInt(), at[0] + (w * .8f).toInt(), at[1] + (y + 80).toInt())
            fun seen() = weight(box[0], box[1], box[2], box[3])
            val blank = seen()
            val down = SystemClock.uptimeMillis()
            scenario.pen(down, MotionEvent.ACTION_DOWN, w * .25f, y)
            for (step in 1..20) { scenario.pen(down, MotionEvent.ACTION_MOVE, w * .25f + w * .5f * step / 20, y + (step % 2) * 20f); SystemClock.sleep(8) }
            SystemClock.sleep(250)
            val whileDown = seen() - blank
            scenario.pen(down, MotionEvent.ACTION_UP, w * .75f, y)
            val samples = ArrayList<Long>()
            val lifted = SystemClock.uptimeMillis()
            var redraws = 0
            while (SystemClock.uptimeMillis() - lifted < 1400) {
                // Ask the page to redraw while the stroke is still on the live layer, as a toolbar or a hint would.
                scenario.onActivity { it.page.invalidate() }; redraws++
                samples.add(seen() - blank)
            }
            val least = samples.min(); val most = samples.max(); val last = samples.last()
            println("INK pencil whileDown=$whileDown afterLift least=$least most=$most last=$last shots=${samples.size} redraws=$redraws")
            assertTrue("The pencil shows while the pen is down", whileDown > 20000)
            assertTrue("The stroke never drops out ($least of $last)", least > last * .8)
            assertTrue("The stroke is never drawn twice ($most of $last)", most < last * 1.2)
        }
    }

    /**
     * Twenty-six strokes as fast as a hand writes. Each one is looked for on the composed screen in
     * every capture from the last lift until long after the page has taken them all: none may be
     * missing on the way from the live layer to the page, and the whole may never get darker.
     * The live layer draws a short stroke a little lighter than the page does, so a stroke counts
     * as there when at least half of its final ink is.
     */
    @Test fun aFastRunOfStrokesStaysOnScreenThroughEveryHandOver() {
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            instrumentation.waitForIdleSync()
            val at = IntArray(2); var w = 0; var h = 0
            scenario.onActivity { a ->
                a.doc = Doc(); a.page.show(a.doc, 0)
                a.page.getLocationOnScreen(at); w = a.page.width; h = a.page.height
            }
            SystemClock.sleep(700)
            val top = h * .5f
            fun x(i: Int) = 180f + (i % 13) * 60
            fun y(i: Int) = top + (i / 13) * 70
            /** Dark pixels around each stroke. */
            fun seen(): IntArray {
                val shot: Bitmap = instrumentation.uiAutomation.takeScreenshot()
                val out = IntArray(26) { i ->
                    var n = 0
                    for (py in (at[1] + y(i) - 12).toInt() until (at[1] + y(i) + 48).toInt()) for (px in (at[0] + x(i) - 10).toInt() until (at[0] + x(i) + 50).toInt()) {
                        val c = shot.getPixel(px.coerceIn(0, shot.width - 1), py.coerceIn(0, shot.height - 1))
                        if (Color.red(c) + Color.green(c) + Color.blue(c) < 300) n++
                    }
                    n
                }
                shot.recycle()
                return out
            }
            val blank = seen().sum()
            val lifted = LongArray(26)
            for (i in 0 until 26) {
                val down = SystemClock.uptimeMillis()
                for (step in 0..6) {
                    val action = if (step == 0) MotionEvent.ACTION_DOWN else if (step < 6) MotionEvent.ACTION_MOVE else MotionEvent.ACTION_UP
                    scenario.pen(down, action, x(i) + step * 11, y(i) + (step % 3) * 18)
                    if (step == 6) lifted[i] = SystemClock.uptimeMillis()
                    SystemClock.sleep(8)
                }
            }
            val written = SystemClock.uptimeMillis()
            val samples = ArrayList<IntArray>()
            val series = ArrayList<String>(); val holding = ArrayList<Int>(); val begun = ArrayList<Long>()
            while (SystemClock.uptimeMillis() - written < 1800) {
                var held = -1
                scenario.onActivity { held = it.page.unsettled }
                begun.add(SystemClock.uptimeMillis())
                val now = seen()
                samples.add(now); holding.add(held); series.add("${SystemClock.uptimeMillis() - written}:${now.sum()}/$held")
            }
            scenario.onActivity { it.page.redraw() }
            SystemClock.sleep(400)
            val page = seen()
            var saved = -1
            scenario.onActivity { saved = it.doc.strokes.size }
            val weakest = samples.minOf { s -> (0 until 26).minOf { s[it].toFloat() / page[it].coerceAtLeast(1) } }
            fun there(n: Int, i: Int) = samples[n][i] >= page[i] * .5f
            // The newest ink can take a moment to appear at all, which says how fast the screen is. What may never
            // happen: ink that was seen goes away, ink is absent once the page has it, or ink stays unseen for as
            // long as UNSEEN. That is shorter than the pause before a hand-over, so ink that only the hand-over
            // brings cannot pass.
            val late = (0 until 26).count { !there(0, it) }
            val missing = samples.indices.sumOf { n -> (0 until 26).count { i -> !there(n, i) && (holding[n] == 0 || (0 until n).any { there(it, i) }) } }
            val unseen = samples.indices.flatMap { n -> (0 until 26).filter { !there(n, it) }.map { begun[n] - lifted[it] } }.maxOrNull() ?: 0L
            val most = samples.maxOf { it.sum() }
            // Which stroke was not there, in which capture, and how many the live layer still held then.
            println("INK gaps " + samples.indices.flatMap { n -> (0 until 26).filter { samples[n][it] < page[it] * .5f }.map { "stroke$it@capture$n(${series[n]})" } }.joinToString(" ").ifEmpty { "none" })
            println("INK run blank=$blank saved=$saved page=${page.sum()} captures=${samples.size} strokesVanished=$missing notYetShownAtFirst=$late longestUnseenMs=$unseen " +
                "weakestStroke=${"%.2f".format(weakest)} most=$most series=${series.joinToString(" ")}")
            assertEquals(26, saved)
            assertTrue("Every stroke of the run is drawn on the page in the end", page.all { it > 40 })
            assertEquals("No stroke is ever missing between the live layer and the page", 0, missing)
            assertTrue("Ink is on screen within $UNSEEN ms of the lift, not only once it is handed over: $unseen ms", unseen < UNSEEN)
            assertTrue("And the run is never drawn twice ($most of ${page.sum()})", most <= page.sum() * 1.03f)
        }
    }

    /** The screen is paused in the same instant as a stroke ends, comes back, and is written on again. */
    @Test fun aStrokeWrittenAsTheScreenPausesIsKeptAndThePenWritesAgainAfterwards() {
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            instrumentation.waitForIdleSync()
            val at = IntArray(2); var w = 0; var h = 0
            scenario.onActivity { a ->
                a.doc = Doc(); a.page.show(a.doc, 0)
                a.page.getLocationOnScreen(at); w = a.page.width; h = a.page.height
            }
            SystemClock.sleep(700)
            fun line(y: Float, lift: Boolean = true) {
                val down = SystemClock.uptimeMillis()
                scenario.pen(down, MotionEvent.ACTION_DOWN, w * .3f, y)
                for (step in 1..10) { scenario.pen(down, MotionEvent.ACTION_MOVE, w * .3f + w * .4f * step / 10, y); SystemClock.sleep(8) }
                if (lift) scenario.pen(down, MotionEvent.ACTION_UP, w * .7f, y)
            }
            fun seen(y: Float) = ink(at[0] + (w * .25f).toInt(), at[1] + (y - 30).toInt(), at[0] + (w * .75f).toInt(), at[1] + (y + 30).toInt())
            for (round in 0 until 3) {
                val y = h * (.3f + round * .15f)
                // Round 0 pauses just after the lift, round 1 with the pen still down, round 2 after a rest.
                line(y, lift = round != 1)
                if (round == 2) SystemClock.sleep(450)
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                SystemClock.sleep(300)
                var held = -1; var active = true
                scenario.onActivity { held = it.page.unsettled; active = it.page.inputActive }
                assertEquals("Nothing waits on the live layer while the screen is paused", 0, held)
                assertTrue("No contact is left open", !active)
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                SystemClock.sleep(500)
                val after = seen(y)
                // Round 1's stroke is cut off by the pause: what was written so far is kept, never dropped.
                assertTrue("The stroke is on screen after coming back ($after)", after > 100)
            }
            val y = h * .8f
            line(y)
            SystemClock.sleep(900)
            var saved = -1
            scenario.onActivity { saved = it.doc.strokes.size }
            val last = seen(y)
            println("INK pause saved=$saved lastStrokeOnScreen=$last")
            assertEquals("Three strokes before the pauses (one cut off and kept) and one after", 4, saved)
            assertTrue("The pen writes again after the screen comes back ($last)", last > 100)
        }
    }
}
