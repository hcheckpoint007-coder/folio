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

/**
 * Pointer streams a tablet can produce, sent to the page of whichever build is installed. It
 * asserts nothing and prints what happened, so the build before and the build after can be compared.
 */
class ContactProbeTest {
    private val pen = 7
    private val finger = 2
    private val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT

    private var wait: (Long) -> Unit = {}
    private fun scene(name: String, block: (send: (Int, List<Pair<Int, Pair<Float, Float>>>, Int) -> Unit, page: InkPage, a: FixtureActivity) -> String) {
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            var said = ""
            scenario.onActivity { a ->
                a.doc = Doc(); a.page.show(a.doc, 0)
                val start = SystemClock.uptimeMillis() - 400
                var time = start
                wait = { time += it }
                val send = { action: Int, points: List<Pair<Int, Pair<Float, Float>>>, flags: Int ->
                    val props = Array(points.size) { i -> MotionEvent.PointerProperties().apply {
                        id = points[i].first; toolType = if (id == pen) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER } }
                    val coords = Array(points.size) { i -> MotionEvent.PointerCoords().apply {
                        x = points[i].second.first; y = points[i].second.second; touchMajor = 3f; pressure = .55f } }
                    time += 10
                    val source = if (points.any { it.first == pen }) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
                    val e = MotionEvent.obtain(start, time, action, points.size, props, coords, 0, 0, 1f, 1f, 0, 0, source, flags)
                    try { a.page.dispatchTouchEvent(e) } finally { e.recycle() }
                    Unit
                }
                said = block(send, a.page, a)
            }
            SystemClock.sleep(900)
            var after = ""
            scenario.onActivity { a -> after = "strokesAfterSettling=${a.doc.strokes.size} strokeStillOpen=${a.page.writingStroke}" }
            println("PEN probe $name: $said $after")
        }
    }

    @Test fun contactsATabletCanProduce() {
        scene("a pen reported down again before it went up") { send, page, a ->
            val y = page.height / 2f
            send(MotionEvent.ACTION_DOWN, listOf(pen to (300f to y)), 0)
            send(MotionEvent.ACTION_MOVE, listOf(pen to (360f to y + 10)), 0)
            send(MotionEvent.ACTION_POINTER_DOWN or second, listOf(finger to (1200f to y), pen to (600f to y)), 0)
            send(MotionEvent.ACTION_MOVE, listOf(finger to (1200f to y), pen to (660f to y + 10)), 0)
            send(MotionEvent.ACTION_POINTER_UP or second, listOf(finger to (1200f to y), pen to (700f to y)), 0)
            send(MotionEvent.ACTION_UP, listOf(finger to (1200f to y)), 0)
            "expected=2 strokes=${a.doc.strokes.size}"
        }
        scene("the stream ends without the pen that was writing") { send, page, a ->
            val y = page.height / 2f
            send(MotionEvent.ACTION_DOWN, listOf(pen to (300f to y)), 0)
            send(MotionEvent.ACTION_MOVE, listOf(pen to (360f to y + 10)), 0)
            send(MotionEvent.ACTION_MOVE, listOf(pen to (420f to y)), 0)
            send(MotionEvent.ACTION_UP, listOf(finger to (1200f to y)), 0)
            "expected=1 strokes=${a.doc.strokes.size}"
        }
        for ((name, step) in listOf("a resting hand nudges the page, then the pen lands" to 8, "a finger scrolls the page a long way, then the pen lands" to 30)) scene(name) { send, page, a ->
            val y = page.height / 2f
            send(MotionEvent.ACTION_DOWN, listOf(finger to (900f to y + 200)), 0)
            for (n in 1..6) send(MotionEvent.ACTION_MOVE, listOf(finger to (900f to y + 200 - n * 50)), 0)
            send(MotionEvent.ACTION_UP, listOf(finger to (900f to y - 100)), 0)
            val start = page.visibleBox()
            // Long enough after the last contact that the hand is not held back as a resting palm.
            wait(3000)
            send(MotionEvent.ACTION_DOWN, listOf(finger to (1100f to y + 100)), 0)
            for (n in 1..6) send(MotionEvent.ACTION_MOVE, listOf(finger to (1100f to y + 100 + n * step)), 0)
            val moved = page.visibleBox()
            send(MotionEvent.ACTION_POINTER_DOWN or second, listOf(finger to (1100f to y + 100 + 6 * step), pen to (700f to y)), 0)
            val back = page.visibleBox() == start
            send(MotionEvent.ACTION_MOVE, listOf(finger to (1100f to y + 100 + 6 * step), pen to (760f to y)), 0)
            send(MotionEvent.ACTION_POINTER_UP, listOf(finger to (1100f to y + 100 + 6 * step), pen to (800f to y)), MotionEvent.FLAG_CANCELED)
            send(MotionEvent.ACTION_MOVE, listOf(pen to (840f to y)), 0)
            send(MotionEvent.ACTION_UP, listOf(pen to (880f to y)), 0)
            "handMovedThePage=${moved != start} pageBackWhenThePenLanded=$back pageAfterTheStroke=${if (page.visibleBox() == start) "whereItWas" else if (page.visibleBox() == moved) "whereTheHandLeftIt" else "elsewhere"} expected=1 strokes=${a.doc.strokes.size}"
        }
        scene("a tap whose down and up are the same point") { send, page, a ->
            val y = page.height / 2f
            for (n in 0 until 20) {
                send(MotionEvent.ACTION_DOWN, listOf(pen to (400f + n * 40 to y)), 0)
                send(MotionEvent.ACTION_UP, listOf(pen to (400f + n * 40 to y)), 0)
            }
            "expected=20 strokes=${a.doc.strokes.size}"
        }
    }

    @Test fun twentyTapsAreVisibleOnThePage() {
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { a ->
                a.doc = Doc(); a.page.show(a.doc, 0)
                val y = a.page.height / 2f
                for (n in 0 until 20) for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
                    val coords = arrayOf(MotionEvent.PointerCoords().apply { x = 400f + n * 40; this.y = y; pressure = .55f })
                    val t = SystemClock.uptimeMillis()
                    val e = MotionEvent.obtain(t, t + if (action == MotionEvent.ACTION_UP) 5 else 0, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
                    try { a.page.dispatchTouchEvent(e) } finally { e.recycle() }
                }
            }
            SystemClock.sleep(1200)
            scenario.onActivity { a ->
                val bitmap = createBitmap(a.page.width, a.page.height)
                a.page.draw(Canvas(bitmap))
                val y = a.page.height / 2
                val paper = bitmap.getPixel(4, y)
                val seen = (0 until 20).count { n -> (-2..2).any { ox -> (-2..2).any { oy -> bitmap.getPixel(400 + n * 40 + ox, y + oy) != paper } } }
                println("PEN probe twenty taps drawn on the page: saved=${a.doc.strokes.size} visible=$seen of 20")
                bitmap.recycle()
            }
        }
    }
}
