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
}
