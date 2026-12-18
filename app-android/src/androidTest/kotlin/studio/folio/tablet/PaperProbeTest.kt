package studio.folio.tablet

import android.graphics.Canvas
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import folio.Doc
import org.junit.Test

/** Prints what happens around the edge of a note's paper. It asserts nothing, so it runs on any build. */
class PaperProbeTest {
    private fun InkPage.touch(down: Long, at: Long, action: Int, tool: Int, x: Float, y: Float) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = if (tool == MotionEvent.TOOL_TYPE_STYLUS) 7 else 2; toolType = tool })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; touchMajor = 3f; pressure = .55f })
        val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
        val e = MotionEvent.obtain(down, at, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, source, 0)
        try { dispatchTouchEvent(e) } finally { e.recycle() }
    }

    private fun InkPage.drag(tool: Int, x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 8) {
        val down = SystemClock.uptimeMillis()
        touch(down, down, MotionEvent.ACTION_DOWN, tool, x0, y0)
        for (i in 1..steps) touch(down, down + i * 10, MotionEvent.ACTION_MOVE, tool, x0 + (x1 - x0) * i / steps, y0 + (y1 - y0) * i / steps)
        touch(down, down + steps * 10 + 10, MotionEvent.ACTION_UP, tool, x1, y1)
    }

    private fun InkPage.pixel(x: Float, y: Float): Int {
        val bitmap = createBitmap(width, height)
        draw(Canvas(bitmap))
        return bitmap.getPixel(x.toInt().coerceIn(0, width - 1), y.toInt().coerceIn(0, height - 1)).also { bitmap.recycle() }
    }

    @Test fun whereTheEmptyNoteAcceptsInkAfterAFarPan() {
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            val hints = ArrayList<String>()
            fun strokes(): Int { var n = 0; scenario.onActivity { n = it.doc.strokes.size }; return n }
            fun settle() { repeat(40) { var ok = false; scenario.onActivity { ok = it.page.canChangePaper() }; if (ok) return; SystemClock.sleep(50) } }
            scenario.onActivity { a ->
                a.doc = Doc()
                a.page.show(a.doc, 0)
                a.page.onError = { hints.add(it) }
            }
            lateinit var report: String
            scenario.onActivity { a ->
                val p = a.page
                val w = p.width.toFloat(); val h = p.height.toFloat()
                val start = p.visibleBox()
                // A finger drags the empty page most of the way off to the right, in two movements.
                repeat(2) { p.drag(MotionEvent.TOOL_TYPE_FINGER, w * .15f, h * .5f, w * .85f, h * .5f) }
                val box = p.visibleBox()
                val leftEdgeOnScreen = -box.left * (w / box.width())
                val inside = p.pixel(minOf(w - 4f, leftEdgeOnScreen + 40f), h * .5f)
                val outside = p.pixel(maxOf(4f, leftEdgeOnScreen - 40f).coerceAtMost(w * .5f), h * .5f)
                report = "view=${w.toInt()}x${h.toInt()} density=${p.resources.displayMetrics.density} " +
                    "pageLeftBefore=${(-start.left * (w / start.width())).toInt()}px pageLeftAfterPan=${leftEdgeOnScreen.toInt()}px " +
                    "centreOnPaper=${box.centerX() in 0f..PAGE_WIDTH} outsideLooksLikePaper=${inside == outside} " +
                    "inside=#${Integer.toHexString(inside)} outside=#${Integer.toHexString(outside)}"
                // The pen writes at the centre of the screen, where the display still looks like paper.
                p.drag(MotionEvent.TOOL_TYPE_STYLUS, w * .5f - 60f, h * .5f, w * .5f + 60f, h * .5f + 30f)
            }
            settle()
            val afterCentre = strokes()
            scenario.onActivity { a ->
                val p = a.page
                p.drag(MotionEvent.TOOL_TYPE_STYLUS, 30f, p.height * .4f, 150f, p.height * .4f + 30f)
            }
            settle()
            println("PAPER $report strokeAtScreenCentreKept=${afterCentre == 1} strokeNearLeftEdgeKept=${strokes() - afterCentre == 1} hints=${hints.size}")
            // Portrait-shaped view: is there screen below the paper that looks like paper?
            scenario.onActivity { a ->
                val p = a.page
                p.resetView()
                val box = p.visibleBox()
                val scale = p.width / box.width()
                val bottom = (PAGE_HEIGHT - box.top) * scale
                println("PAPER fit: paperBottomOnScreen=${bottom.toInt()}px of ${p.height}px, paperTopOnScreen=${(-box.top * scale).toInt()}px")
            }
        }
    }
}
